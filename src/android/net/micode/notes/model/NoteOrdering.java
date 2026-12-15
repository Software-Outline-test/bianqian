package net.micode.notes.model;

import android.content.ContentProviderOperation;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.OperationApplicationException;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.RemoteException;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.tool.NotePreview;
import net.micode.notes.tool.SafeLog;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;

/** Local list preferences and guarded mutations; pinning never changes note content or edit time. */
public final class NoteOrdering {
    public static final int MODIFIED = 0;
    public static final int MODIFIED_ASC = 1;
    public static final int TITLE_ASC = 2;
    public static final int TITLE_DESC = 3;
    public static final String PREFERENCES = "note_list_options";
    public static final String SORT_KEY = "sort_mode";
    private NoteOrdering() { }

    public static int normalize(int mode) { return mode >= MODIFIED && mode <= TITLE_DESC ? mode : MODIFIED; }
    public static int load(Context context) {
        return normalize(context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getInt(SORT_KEY, MODIFIED));
    }
    public static boolean save(Context context, int mode) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
                .putInt(SORT_KEY, normalize(mode)).commit();
    }

    public static boolean setPinned(ContentResolver resolver, long id, boolean expected, boolean pinned) {
        return setPinned(resolver, Collections.singletonMap(id, expected), pinned);
    }

    /** All selected notes and folders commit together, including validation of unchanged members. */
    public static boolean setPinned(ContentResolver resolver, Map<Long, Boolean> expected, boolean pinned) {
        if (expected == null || expected.isEmpty()) { return false; }
        try {
            ArrayList<ContentProviderOperation> changes = new ArrayList<ContentProviderOperation>();
            ContentValues values = new ContentValues();
            values.put(NoteColumns.PINNED, pinned ? 1 : 0);
            for (Map.Entry<Long, Boolean> entry : expected.entrySet()) {
                if (entry.getKey() == null || entry.getKey() <= 0 || entry.getValue() == null) { return false; }
                changes.add(ContentProviderOperation.newUpdate(
                        ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, entry.getKey()))
                        .withValues(values).withSelection(
                                RecycleBin.ACTIVE + " AND " + NoteColumns.TYPE + " IN (?,?) AND "
                                        + NoteColumns.PINNED + "=?", new String[] {
                                        String.valueOf(Notes.TYPE_NOTE), String.valueOf(Notes.TYPE_FOLDER),
                                        entry.getValue() ? "1" : "0"})
                        .withExpectedCount(1).build());
            }
            resolver.applyBatch(Notes.AUTHORITY, changes);
            return true;
        } catch (RemoteException | OperationApplicationException | RuntimeException failure) {
            SafeLog.error("NoteOrdering", "Change pinned state failed", failure);
            return false;
        }
    }

    public static boolean folderNameExists(ContentResolver resolver, String name, long exceptId) {
        try (Cursor cursor = resolver.query(Notes.CONTENT_NOTE_URI, new String[] {NoteColumns.ID},
                RecycleBin.ACTIVE + " AND " + NoteColumns.TYPE + "=? AND " + NoteColumns.SNIPPET
                        + "=? AND " + NoteColumns.ID + "<>?", new String[] {String.valueOf(Notes.TYPE_FOLDER),
                        name, String.valueOf(exceptId)}, null)) {
            if (cursor == null) { throw new IllegalStateException("Folder query unavailable"); }
            return cursor.getCount() > 0;
        }
    }

    public static boolean renameFolder(ContentResolver resolver, long id, String expected, String name) {
        if (id <= 0 || name == null || name.trim().length() == 0 || expected == null) { return false; }
        name = name.trim();
        try {
            ArrayList<ContentProviderOperation> changes = new ArrayList<ContentProviderOperation>();
            changes.add(ContentProviderOperation.newAssertQuery(Notes.CONTENT_NOTE_URI)
                    .withSelection(RecycleBin.ACTIVE + " AND " + NoteColumns.TYPE + "=? AND "
                            + NoteColumns.SNIPPET + "=? AND " + NoteColumns.ID + "<>?",
                            new String[] {String.valueOf(Notes.TYPE_FOLDER), name, String.valueOf(id)})
                    .withExpectedCount(0).build());
            ContentValues values = new ContentValues();
            values.put(NoteColumns.SNIPPET, name);
            values.put(NoteColumns.LOCAL_MODIFIED, 1);
            values.put(NoteColumns.MODIFIED_DATE, System.currentTimeMillis());
            changes.add(ContentProviderOperation.newUpdate(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id))
                    .withValues(values).withSelection(RecycleBin.ACTIVE + " AND " + NoteColumns.TYPE
                            + "=? AND " + NoteColumns.SNIPPET + "=?", new String[] {
                            String.valueOf(Notes.TYPE_FOLDER), expected}).withExpectedCount(1).build());
            resolver.applyBatch(Notes.AUTHORITY, changes);
            return true;
        } catch (RemoteException | OperationApplicationException | RuntimeException failure) {
            SafeLog.error("NoteOrdering", "Rename folder failed", failure);
            return false;
        }
    }

    /** Called off the UI thread. Title sorting uses exactly the title displayed by the list. */
    public static Cursor query(ContentResolver resolver, String[] projection, String selection,
            String[] args, int mode, Locale locale) {
        mode = normalize(mode);
        String partition = NoteColumns.PINNED + " DESC,CASE WHEN " + NoteColumns.TYPE
                + " IN (" + Notes.TYPE_FOLDER + "," + Notes.TYPE_SYSTEM + ") THEN 0 ELSE 1 END,";
        String direction = mode == MODIFIED_ASC ? " ASC," : " DESC,";
        Cursor source = resolver.query(Notes.CONTENT_NOTE_URI, projection, selection, args,
                partition + NoteColumns.MODIFIED_DATE + direction + NoteColumns.ID + " DESC");
        if (source == null || mode == MODIFIED || mode == MODIFIED_ASC) { return source; }
        MatrixCursor result = null;
        try {
            ArrayList<Row> rows = new ArrayList<Row>();
            int id = source.getColumnIndexOrThrow(NoteColumns.ID);
            int type = source.getColumnIndexOrThrow(NoteColumns.TYPE);
            int pin = source.getColumnIndexOrThrow(NoteColumns.PINNED);
            int title = source.getColumnIndexOrThrow(NoteColumns.TITLE);
            int body = source.getColumnIndexOrThrow(NoteColumns.SNIPPET);
            while (source.moveToNext()) {
                Object[] values = new Object[projection.length];
                for (int i = 0; i < values.length; i++) {
                    switch (source.getType(i)) {
                        case Cursor.FIELD_TYPE_NULL: values[i] = null; break;
                        case Cursor.FIELD_TYPE_INTEGER: values[i] = source.getLong(i); break;
                        case Cursor.FIELD_TYPE_FLOAT: values[i] = source.getDouble(i); break;
                        case Cursor.FIELD_TYPE_BLOB: values[i] = source.getBlob(i); break;
                        default: values[i] = source.getString(i); break;
                    }
                }
                boolean folder = source.getInt(type) != Notes.TYPE_NOTE;
                String label = folder ? source.getString(body)
                        : NotePreview.title(source.getString(title), source.getString(body));
                rows.add(new Row(values, source.getLong(id), source.getInt(pin) != 0, folder, label));
            }
            Collator collator = Collator.getInstance(locale);
            collator.setStrength(Collator.PRIMARY);
            final boolean reverse = mode == TITLE_DESC;
            // Match the SQL grouping above. Descending order reverses titles only, keeping pins first.
            Collections.sort(rows, (a, b) -> {
                if (a.pinned != b.pinned) { return a.pinned ? -1 : 1; }
                if (a.folder != b.folder) { return a.folder ? -1 : 1; }
                int order = reverse ? collator.compare(b.title, a.title) : collator.compare(a.title, b.title);
                return order != 0 ? order : Long.compare(b.id, a.id);
            });
            result = new MatrixCursor(projection, rows.size());
            for (Row row : rows) { result.addRow(row.values); }
            return result;
        } catch (RuntimeException | OutOfMemoryError failure) {
            if (result != null) { result.close(); }
            throw failure;
        } finally { source.close(); }
    }

    private static final class Row {
        final Object[] values;
        final long id;
        final boolean pinned, folder;
        final String title;
        Row(Object[] values, long id, boolean pinned, boolean folder, String title) {
            this.values = values; this.id = id; this.pinned = pinned; this.folder = folder;
            this.title = title == null ? "" : title;
        }
    }
}
