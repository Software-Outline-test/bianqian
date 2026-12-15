package net.micode.notes.model;

import android.content.ContentProviderOperation;
import android.content.ContentProviderResult;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.OperationApplicationException;
import android.database.Cursor;
import android.os.RemoteException;
import android.text.TextUtils;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.DataColumns;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.tool.SafeLog;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Recoverable deletion. The legacy -3 folder remains a separate sync tombstone queue. */
public final class RecycleBin {
    public static final String ACTIVE = NoteColumns.RECYCLED_DATE + "=0 AND "
            + NoteColumns.PARENT_ID + " NOT IN (" + Notes.ID_TRASH_FOLER + ","
            + Notes.ID_RECYCLE_FOLDER + ")";
    public static final String RECYCLED = NoteColumns.RECYCLED_DATE + ">0";
    private static final String[] PROJECTION = {
        NoteColumns.ID, NoteColumns.PARENT_ID, NoteColumns.TYPE, NoteColumns.SNIPPET,
        NoteColumns.TAGS, NoteColumns.BG_COLOR_ID, NoteColumns.ALERTED_DATE,
        NoteColumns.WIDGET_ID, NoteColumns.WIDGET_TYPE, NoteColumns.RECYCLED_DATE,
        NoteColumns.RECYCLE_PARENT_ID, NoteColumns.RECYCLE_GROUP, NoteColumns.GTASK_ID,
        NoteColumns.VERSION, NoteColumns.TITLE
    };

    public static final class Item {
        public final long id, parentId, alertDate, deletedDate, originalParent, version;
        public final int type, tags, color, widgetId, widgetType;
        public final String content, group, syncId, title;

        private Item(Cursor cursor) {
            id = cursor.getLong(0);
            parentId = cursor.getLong(1);
            type = cursor.getInt(2);
            content = cursor.getString(3);
            tags = cursor.getInt(4);
            color = cursor.getInt(5);
            alertDate = cursor.getLong(6);
            widgetId = cursor.getInt(7);
            widgetType = cursor.getInt(8);
            deletedDate = cursor.getLong(9);
            originalParent = cursor.getLong(10);
            group = cursor.getString(11);
            syncId = cursor.getString(12);
            version = cursor.getLong(13);
            title = cursor.getString(14);
        }

        public boolean isRecycled() {
            return deletedDate > 0;
        }

        public boolean isActive() {
            return deletedDate == 0 && parentId != Notes.ID_TRASH_FOLER
                    && parentId != Notes.ID_RECYCLE_FOLDER;
        }
    }

    public static final class Result {
        public final boolean success;
        public final List<Item> affected;

        private Result(boolean success, Collection<Item> affected) {
            this.success = success;
            this.affected = Collections.unmodifiableList(new ArrayList<Item>(affected));
        }
    }

    private RecycleBin() { }

    public static List<Item> list(ContentResolver resolver) {
        ArrayList<Item> items = new ArrayList<Item>();
        try (Cursor cursor = resolver.query(Notes.CONTENT_NOTE_URI, PROJECTION, RECYCLED,
                null, NoteColumns.RECYCLED_DATE + " DESC," + NoteColumns.ID + " DESC")) {
            if (cursor == null) {
                throw new IllegalStateException("Recycle query failed");
            }
            while (cursor.moveToNext()) {
                items.add(new Item(cursor));
            }
        }
        return items;
    }

    public static int count(ContentResolver resolver) {
        try (Cursor cursor = resolver.query(Notes.CONTENT_NOTE_URI, new String[] {"COUNT(*)"},
                RECYCLED, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) {
                throw new IllegalStateException("Recycle count query failed");
            }
            return cursor.getInt(0);
        }
    }

    /** Read current metadata for post-commit reminders and widget refresh. */
    public static Result snapshot(ContentResolver resolver,long id) {
        Item item=readAll(resolver).get(id);
        return new Result(item!=null,item==null?Collections.<Item>emptyList():Collections.singletonList(item));
    }

    public static Result trash(ContentResolver resolver, Collection<Long> ids) {
        try {
            Map<Long, Item> all = readAll(resolver);
            LinkedHashMap<Long, Item> selected = requireItems(all, ids, false);
            LinkedHashMap<Long, Item> affected = new LinkedHashMap<Long, Item>();
            Map<Long, String> groups = new LinkedHashMap<Long, String>();
            // Visit folders first so an overlapping child selection shares its folder's batch.
            for (Item item : selected.values()) {
                if (item.type == Notes.TYPE_FOLDER) {
                    collectActive(item, UUID.randomUUID().toString(), all, affected, groups,
                            new HashSet<Long>());
                }
            }
            for (Item item : selected.values()) {
                collectActive(item, "", all, affected, groups, new HashSet<Long>());
            }
            long now = Math.max(1, System.currentTimeMillis());
            ArrayList<ContentProviderOperation> operations = new ArrayList<ContentProviderOperation>();
            for (Item item : affected.values()) {
                ContentValues values = new ContentValues();
                values.put(NoteColumns.PARENT_ID, Notes.ID_RECYCLE_FOLDER);
                values.put(NoteColumns.RECYCLED_DATE, now);
                values.put(NoteColumns.RECYCLE_PARENT_ID, item.parentId);
                values.put(NoteColumns.RECYCLE_GROUP, groups.get(item.id));
                values.put(NoteColumns.LOCAL_MODIFIED, 1);
                operations.add(update(item, values, false));
            }
            return commit(resolver, operations, affected.values());
        } catch (RuntimeException error) {
            return failed(error);
        }
    }

    public static Result restore(ContentResolver resolver, Collection<Long> ids) {
        try {
            Map<Long, Item> all = readAll(resolver);
            LinkedHashMap<Long, Item> selected = expandRecycled(all, ids);
            LinkedHashMap<Long, Item> pending = new LinkedHashMap<Long, Item>(selected);
            Set<Long> restored = new HashSet<Long>();
            Set<Integer> restoredWidgets = new HashSet<Integer>();
            ArrayList<ContentProviderOperation> operations = new ArrayList<ContentProviderOperation>();
            while (!pending.isEmpty()) {
                boolean progressed = false;
                for (Item item : new ArrayList<Item>(pending.values())) {
                    if (pending.containsKey(item.originalParent)) {
                        continue;
                    }
                    Item parent = all.get(item.originalParent);
                    long destination = validParent(parent, restored)
                            ? item.originalParent : Notes.ID_ROOT_FOLDER;
                    ContentValues values = clearRecycleFields();
                    values.put(NoteColumns.PARENT_ID, destination);
                    values.put(NoteColumns.LOCAL_MODIFIED, 1);
                    if (widgetClaimedByAnother(item, all) || (item.widgetId > 0
                            && !restoredWidgets.add(item.widgetId))) {
                        values.put(NoteColumns.WIDGET_ID, 0);
                        values.put(NoteColumns.WIDGET_TYPE, Notes.TYPE_WIDGET_INVALIDE);
                    }
                    operations.add(update(item, values, true));
                    restored.add(item.id);
                    pending.remove(item.id);
                    progressed = true;
                }
                if (!progressed) {
                    throw new IllegalStateException("Cyclic recycle parent links");
                }
            }
            return commit(resolver, operations, selected.values());
        } catch (RuntimeException error) {
            return failed(error);
        }
    }

    /** Permanently clear user content; synced rows retain only their deletion tombstone. */
    public static Result purge(ContentResolver resolver, Collection<Long> ids) {
        try {
            Map<Long, Item> all = readAll(resolver);
            LinkedHashMap<Long, Item> selected = expandRecycled(all, ids);
            ArrayList<ContentProviderOperation> operations = new ArrayList<ContentProviderOperation>();
            for (Item item : selected.values()) {
                if (TextUtils.isEmpty(item.syncId)) {
                    operations.add(ContentProviderOperation.newDelete(ContentUris.withAppendedId(
                            Notes.CONTENT_NOTE_URI, item.id)).withSelection(RECYCLED + " AND "
                            + NoteColumns.VERSION + "=?", new String[] {String.valueOf(item.version)})
                            .withExpectedCount(1).build());
                } else {
                    operations.add(ContentProviderOperation.newDelete(Notes.CONTENT_DATA_URI)
                            .withSelection(DataColumns.NOTE_ID + "=?",
                                    new String[] {String.valueOf(item.id)}).build());
                    ContentValues values = clearRecycleFields();
                    values.put(NoteColumns.PARENT_ID, Notes.ID_TRASH_FOLER);
                    values.put(NoteColumns.SNIPPET, "");
                    values.put(NoteColumns.TITLE, "");
                    values.put(NoteColumns.TAGS, 0);
                    values.put(NoteColumns.PINNED, 0);
                    values.put(NoteColumns.ATTACHMENTS, "[]");
                    values.put(NoteColumns.ALERTED_DATE, 0);
                    values.put(NoteColumns.WIDGET_ID, 0);
                    values.put(NoteColumns.WIDGET_TYPE, Notes.TYPE_WIDGET_INVALIDE);
                    values.put(NoteColumns.LOCAL_MODIFIED, 1);
                    operations.add(update(item, values, true));
                }
            }
            // Separately deleted children may outlive a permanently removed folder. On restore
            // they must be uploaded as new notes, rather than deleted by a stale cloud identity.
            for (Item item : all.values()) {
                if (item.isRecycled() && !selected.containsKey(item.id)
                        && hasSelectedAncestor(item, selected, all)) {
                    ContentValues values = new ContentValues();
                    values.put(NoteColumns.GTASK_ID, "");
                    values.put(NoteColumns.SYNC_ID, 0);
                    operations.add(update(item, values, true));
                }
            }
            return commit(resolver, operations, selected.values());
        } catch (RuntimeException error) {
            return failed(error);
        }
    }

    private static LinkedHashMap<Long, Item> readAll(ContentResolver resolver) {
        LinkedHashMap<Long, Item> all = new LinkedHashMap<Long, Item>();
        try (Cursor cursor = resolver.query(Notes.CONTENT_NOTE_URI, PROJECTION, null,
                null, NoteColumns.ID + " ASC")) {
            if (cursor == null) {
                throw new IllegalStateException("Recycle snapshot query failed");
            }
            while (cursor.moveToNext()) {
                Item item = new Item(cursor);
                all.put(item.id, item);
            }
        }
        return all;
    }

    private static LinkedHashMap<Long, Item> requireItems(Map<Long, Item> all,
            Collection<Long> ids, boolean recycled) {
        if (ids == null || ids.isEmpty()) {
            throw new IllegalArgumentException("No recycle items selected");
        }
        LinkedHashMap<Long, Item> selected = new LinkedHashMap<Long, Item>();
        for (Long id : ids) {
            Item item = all.get(id);
            if (item == null || id <= 0 || item.type == Notes.TYPE_SYSTEM
                    || (recycled ? !item.isRecycled() : !item.isActive())) {
                throw new IllegalArgumentException("Recycle selection changed");
            }
            selected.put(id, item);
        }
        return selected;
    }

    private static void collectActive(Item item, String group, Map<Long, Item> all,
            Map<Long, Item> affected, Map<Long, String> groups, Set<Long> path) {
        if (path.contains(item.id)) {
            throw new IllegalStateException("Cyclic folder links");
        }
        if (affected.containsKey(item.id)) {
            return;
        }
        path.add(item.id);
        affected.put(item.id, item);
        groups.put(item.id, group);
        if (item.type == Notes.TYPE_FOLDER) {
            for (Item child : all.values()) {
                if (child.parentId == item.id && child.isActive() && child.id > 0) {
                    collectActive(child, group, all, affected, groups, path);
                }
            }
        }
        path.remove(item.id);
    }

    // Only include descendants deleted with the folder. Earlier deletions remain independent.
    private static LinkedHashMap<Long, Item> expandRecycled(Map<Long, Item> all,
            Collection<Long> ids) {
        LinkedHashMap<Long, Item> selected = requireItems(all, ids, true);
        for (Item folder : new ArrayList<Item>(selected.values())) {
            if (folder.type == Notes.TYPE_FOLDER && !TextUtils.isEmpty(folder.group)) {
                for (Item child : all.values()) {
                    if (child.isRecycled() && folder.group.equals(child.group)
                            && hasSelectedAncestor(child,
                                    Collections.singletonMap(folder.id, folder), all)) {
                        selected.put(child.id, child);
                    }
                }
            }
        }
        return selected;
    }

    private static boolean hasSelectedAncestor(Item item, Map<Long, Item> selected,
            Map<Long, Item> all) {
        long parentId = item.originalParent;
        Set<Long> visited = new HashSet<Long>();
        while (parentId > 0 && visited.add(parentId)) {
            if (selected.containsKey(parentId)
                    && selected.get(parentId).type == Notes.TYPE_FOLDER) {
                return true;
            }
            Item parent = all.get(parentId);
            if (parent == null) {
                break;
            }
            parentId = parent.isRecycled() ? parent.originalParent : parent.parentId;
        }
        return false;
    }

    private static boolean validParent(Item parent, Set<Long> restored) {
        return parent != null && (parent.id == Notes.ID_ROOT_FOLDER
                || parent.id == Notes.ID_CALL_RECORD_FOLDER
                || (parent.type == Notes.TYPE_FOLDER && (parent.isActive()
                        || restored.contains(parent.id))));
    }

    private static boolean widgetClaimedByAnother(Item item, Map<Long, Item> all) {
        if (item.widgetId <= 0) {
            return false;
        }
        for (Item other : all.values()) {
            if (other.id != item.id && other.type == Notes.TYPE_NOTE && other.isActive()
                    && other.widgetId == item.widgetId) {
                return true;
            }
        }
        return false;
    }

    private static ContentValues clearRecycleFields() {
        ContentValues values = new ContentValues();
        values.put(NoteColumns.RECYCLED_DATE, 0);
        values.put(NoteColumns.RECYCLE_PARENT_ID, 0);
        values.put(NoteColumns.RECYCLE_GROUP, "");
        return values;
    }

    private static ContentProviderOperation update(Item item, ContentValues values,
            boolean recycled) {
        return ContentProviderOperation.newUpdate(ContentUris.withAppendedId(
                Notes.CONTENT_NOTE_URI, item.id)).withValues(values)
                .withSelection((recycled ? RECYCLED : ACTIVE) + " AND " + NoteColumns.VERSION
                        + "=?", new String[] {String.valueOf(item.version)})
                .withExpectedCount(1).build();
    }

    private static Result commit(ContentResolver resolver,
            ArrayList<ContentProviderOperation> operations, Collection<Item> affected) {
        try {
            ContentProviderResult[] results = resolver.applyBatch(Notes.AUTHORITY, operations);
            if (results == null || results.length != operations.size()) {
                throw new IllegalStateException("Incomplete recycle transaction result");
            }
            return new Result(true, affected);
        } catch (RemoteException | OperationApplicationException | RuntimeException error) {
            return failed(error);
        }
    }

    private static Result failed(Exception error) {
        SafeLog.error("RecycleBin", "Recycle operation failed", error);
        return new Result(false, Collections.<Item>emptyList());
    }
}
