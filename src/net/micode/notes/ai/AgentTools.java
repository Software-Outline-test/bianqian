package net.micode.notes.ai;

import android.content.ContentProviderOperation;
import android.content.ContentProviderResult;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.database.Cursor;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.DataColumns;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.Notes.TextNote;
import net.micode.notes.model.RecycleBin;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Device-side note capabilities. Native review tokens guard destructive and replacement changes.
 */
public final class AgentTools {
    private static final String[] TAGS = {
        "STUDY", "WORK", "LIFE", "MEETING", "TODO", "IDEA", "REFERENCE", "IMPORTANT"
    };
    private final ContentResolver resolver;
    private final Set<Long> allowed = new HashSet<>();
    private final Set<Long> recycledAllowed = new HashSet<>(), folders = new HashSet<>();
    private final Map<String, Proposal> proposals = new HashMap<>();
    private static final String[] META = {
        NoteColumns.PARENT_ID,
        NoteColumns.PINNED,
        NoteColumns.BG_COLOR_ID,
        NoteColumns.ALERTED_DATE,
        NoteColumns.ATTACHMENTS,
        NoteColumns.RECYCLED_DATE,
        NoteColumns.RECYCLE_PARENT_ID,
        NoteColumns.RECYCLE_GROUP,
        NoteColumns.WIDGET_ID,
        NoteColumns.WIDGET_TYPE
    };
    private final Map<Long, Row> reads = new HashMap<>();
    private final Map<String, JSONObject> calls = new HashMap<>(),
            creations = new HashMap<>(),
            updates = new HashMap<>();
    private final Map<String, String> callInputs = new HashMap<>();
    private Frame current = new Frame();
    private final ArrayList<Frame> journal = new ArrayList<>();
    private String inputTitle = "", inputBody = "";
    private boolean inputRead;
    private boolean originalUpdatesAllowed;
    private long destinationId;
    private String destinationMode = "new";
    private boolean reviewedTextCreation;

    public static final class MapPreview {
        public final String title, mapJson, targetTitle;
        public final long targetId;
        private final JSONObject arguments;
        private final Map<Long, Row> sources;

        private MapPreview(String title, String json, long target, JSONObject args, Map<Long, Row> rows) {
            this.title = title;
            mapJson = json;
            targetId = target;
            Row targetRow = rows.get(target);
            targetTitle = targetRow == null ? "" : net.micode.notes.tool.NotePreview.title(
                    targetRow.title, targetRow.body);
            arguments = args;
            sources = rows;
        }
    }

    public synchronized MapPreview previewMap(JSONObject args) throws Exception {
        net.micode.notes.model.MindMap map = net.micode.notes.model.MindMap.parse(
                new JSONObject().put("version", 1).put("nodes", args.getJSONArray("nodes")).toString());
        String title = args.getString("title").trim();
        if (title.isEmpty() || title.length() > 120) throw new IllegalArgumentException("Invalid title");
        JSONObject copy = new JSONObject(args.toString());
        long target = mapTarget(args);
        JSONArray ids = copy.optJSONArray("source_ids");
        if (ids == null) ids = new JSONArray();
        if (target > 0) {
            boolean included = false;
            for (int i = 0; i < ids.length(); i++) included |= ids.getLong(i) == target;
            if (!included) ids.put(target);
        }
        if (ids.length() > 3) throw new IllegalArgumentException("Too many sources");
        Map<Long, Row> sources = new HashMap<>();
        for (int i = 0; i < ids.length(); i++) {
            long id = ids.getLong(i);
            Row row = reads.get(id);
            if (row == null || row.body.length() > 3000) {
                throw new IllegalArgumentException("Read the complete source first");
            }
            sources.put(id, row.copy());
        }
        copy.put("source_ids", ids);
        return new MapPreview(title, map.json(), target, copy, sources);
    }

    public synchronized JSONObject insertMapPreview(MapPreview preview, boolean asNew) {
        beginCommand(java.util.UUID.randomUUID().toString(), "", "");
        try {
            for (Row row : preview.sources.values()) {
                reads.put(row.id, row.copy());
                allowed.add(row.id);
            }
            setDestination(asNew ? 0 : preview.targetId, asNew ? "new" : "map");
            return execute("insert_preview", "create_mind_map", preview.arguments);
        } finally {
            finishCommand();
        }
    }

    public synchronized void setDestination(long id, String mode) {
        destinationId = id;
        destinationMode = mode;
    }

    public synchronized void setSource(long id) {
        if (id > 0) allowed.add(id);
    }

    public synchronized void allowReviewedTextCreation(boolean allowed) {
        reviewedTextCreation = allowed && "new".equals(destinationMode);
    }

    synchronized AgentWriteTarget writeTargets(String title) {
        return new AgentWriteTarget(resolver, title);
    }

    /** Only the UI context or a native target choice can designate an existing destination. */
    public synchronized long mapTarget(JSONObject args) {
        if ("new".equals(destinationMode)) return 0;
        if (destinationId > 0) return destinationId;
        return 0;
    }

    public synchronized void allowOriginalUpdates(boolean allowed) {
        originalUpdatesAllowed = allowed;
    }

    private boolean cancelled;
    private Set<Long> protectedNotes = new HashSet<>();

    public synchronized void setProtected(Set<Long> ids) {
        protectedNotes = new HashSet<>(ids);
    }

    private static final class Row {
        long id, version, dataId;
        int tags, mode;
        String title, body, mindMap = "";
        ContentValues metadata = new ContentValues();

        Row copy() {
            Row copy = new Row();
            copy.id = id;
            copy.version = version;
            copy.tags = tags;
            copy.mode = mode;
            copy.title = title;
            copy.body = body;
            copy.mindMap = mindMap;
            copy.dataId = dataId;
            copy.metadata = new ContentValues(metadata);
            return copy;
        }
    }

    private static final class Change {
        int oldTags;
        long version, beforeVersion;

        Change(int tags, long version) {
            oldTags = tags;
            this.version = version;
        }
    }

    private static final class EditChange {
        Row before;
        long version;

        EditChange(Row before, long version) {
            this.before = before.copy();
            this.version = version;
        }
    }

    private static final class Frame {
        String taskId = "";
        final Map<Long, Long> created = new LinkedHashMap<>();
        final Map<Long, Change> tags = new LinkedHashMap<>();
        final Map<Long, EditChange> edits = new LinkedHashMap<>();

        boolean empty() {
            return created.isEmpty() && tags.isEmpty() && edits.isEmpty();
        }
    }

    public AgentTools(ContentResolver resolver) {
        this.resolver = resolver;
    }

    public synchronized void beginCommand() {
        beginCommand(java.util.UUID.randomUUID().toString(), "", "");
    }

    public synchronized void beginCommand(String taskId, String title, String body) {
        allowed.clear();
        recycledAllowed.clear();
        folders.clear();
        proposals.clear();
        reads.clear();
        calls.clear();
        callInputs.clear();
        creations.clear();
        updates.clear();
        current = new Frame();
        current.taskId = taskId;
        inputTitle = title;
        inputBody = body;
        inputRead = false;
        originalUpdatesAllowed = false;
        destinationId = 0;
        destinationMode = "new";
        reviewedTextCreation = false;
        cancelled = false;
    }

    public synchronized void cancel() {
        cancelled = true;
    }

    public synchronized void restartForBacktrack(String taskId, String title, String body) {
        Set<Long> searched = new HashSet<>(allowed);
        beginCommand(taskId, title, body);
        allowed.addAll(searched);
    }

    public synchronized void finishCommand() {
        reviewedTextCreation = false;
        if (!current.empty()) {
            journal.add(current);
            if (journal.size() > 10) {
                journal.remove(0);
            }
            current = new Frame();
        }
    }

    public synchronized boolean canUndo() {
        return !journal.isEmpty();
    }

    public synchronized boolean hasWrites() {
        return !current.empty();
    }

    public synchronized boolean lastTask(String id) {
        return canUndo() && journal.get(journal.size() - 1).taskId.equals(id);
    }

    public synchronized int undoDepth() {
        return journal.size();
    }

    public synchronized Set<Long> lastAffectedIds() {
        Set<Long> ids = new HashSet<>();
        if (!journal.isEmpty()) {
            Frame frame = journal.get(journal.size() - 1);
            ids.addAll(frame.created.keySet());
            ids.addAll(frame.tags.keySet());
            ids.addAll(frame.edits.keySet());
        }
        return ids;
    }

    public synchronized JSONObject execute(String callId, String name, JSONObject args) {
        if (cancelled) {
            return error("CANCELLED");
        }
        String signature = name + args.toString();
        if (calls.containsKey(callId)) {
            return signature.equals(callInputs.get(callId))
                    ? calls.get(callId)
                    : error("CALL_ID_CONFLICT");
        }
        JSONObject result;
        try {
            switch (name) {
                case "search_notes":
                    result = search(args);
                    break;
                case "list_recycled":
                    result = search(args, true);
                    break;
                case "list_folders":
                    result = listFolders();
                    break;
                case "read_note":
                    result = read(args.getLong("id"), args.optInt("offset", 0));
                    break;
                case "read_input":
                    if (inputBody.isEmpty()) {
                        result = error("NO_SELECTED_INPUT");
                    } else {
                        inputRead = true;
                        result =
                                new JSONObject()
                                        .put("success", true)
                                        .put("title", inputTitle)
                                        .put(
                                                "body",
                                                inputBody.substring(
                                                        0, Math.min(3000, inputBody.length())))
                                        .put("truncated", inputBody.length() > 3000);
                    }
                    break;
                case "create_mind_map":
                    long target = mapTarget(args);
                    if (target > 0) {
                        result =
                                update(
                                        new JSONObject(args.toString())
                                                .put("id", target)
                                                .put("mode", "replace"),
                                        true);
                        break;
                    }
                    if (!"new".equals(destinationMode) && !inputRead) {
                        result = error("SELECT_MAP_SOURCE");
                        break;
                    }
                    net.micode.notes.model.MindMap map =
                            net.micode.notes.model.MindMap.parse(
                                    new JSONObject()
                                            .put("version", 1)
                                            .put("nodes", args.getJSONArray("nodes"))
                                            .toString());
                    JSONObject data =
                            new JSONObject(args.toString())
                                    .put("body", map.outline())
                                    .put("checklist", false)
                                    .put("_mind_map", map.json());
                    result = create(data);
                    break;
                case "create_note":
                    if ("map".equals(destinationMode)) {
                        result = error("MAP_TOOL_REQUIRED_USE_ORIGINAL");
                        break;
                    }
                    if ("append".equals(destinationMode) || "replace".equals(destinationMode)) {
                        long textTarget = mapTarget(args);
                        if (textTarget <= 0) {
                            result = error("SELECT_NOTE_SOURCE");
                            break;
                        }
                        JSONObject routed =
                                new JSONObject(args.toString())
                                        .put("id", textTarget)
                                        .put("mode", destinationMode);
                        routed.remove("title");
                        result = update(routed);
                    } else {
                        result = create(args);
                    }
                    break;
                case "set_note_mind_map":
                    result = update(new JSONObject(args.toString()).put("mode", "replace"), true);
                    break;
                case "update_note":
                    result = update(args);
                    break;
                case "merge_note_tags":
                    result = merge(args);
                    break;
                case "set_note_properties":
                case "edit_checklist_item":
                case "edit_note_text":
                case "remove_attachment":
                case "delete_note":
                case "restore_note":
                case "remove_mind_map":
                    result = error("NATIVE_REVIEW_REQUIRED");
                    break;
                default:
                    result = error("UNSUPPORTED_TOOL");
            }
        } catch (Exception failure) {
            result = error("NOTE_OPERATION_FAILED");
        }
        calls.put(callId, result);
        callInputs.put(callId, signature);
        return result;
    }

    private JSONObject search(JSONObject args) throws Exception {
        return search(args, false);
    }

    private JSONObject search(JSONObject args, boolean recycled) throws Exception {
        String query = args.optString("query", "");
        int limit = args.optInt("limit", 5);
        if (query.length() > 80 || limit < 1 || limit > 10) {
            return error("INVALID_SEARCH");
        }
        String where =
                (recycled ? RecycleBin.RECYCLED : RecycleBin.ACTIVE)
                        + " AND "
                        + NoteColumns.TYPE
                        + "=?";
        ArrayList<String> parameters = new ArrayList<>();
        parameters.add(String.valueOf(Notes.TYPE_NOTE));
        if (!query.isEmpty()) {
            where +=
                    " AND ("
                            + NoteColumns.TITLE
                            + " LIKE ? ESCAPE '\\' OR "
                            + NoteColumns.SNIPPET
                            + " LIKE ? ESCAPE '\\')";
            String pattern =
                    "%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            parameters.add(pattern);
            parameters.add(pattern);
        }
        if (!args.isNull("tag") && args.has("tag")) {
            int tag = mask(new JSONArray().put(args.getString("tag")));
            where += " AND (" + NoteColumns.TAGS + " & ?)<>0";
            parameters.add(String.valueOf(tag));
        }
        JSONArray notes = new JSONArray();
        boolean more = false;
        try (Cursor cursor =
                resolver.query(
                        Notes.CONTENT_NOTE_URI,
                        new String[] {
                            NoteColumns.ID, NoteColumns.TITLE, NoteColumns.SNIPPET, NoteColumns.TAGS
                        },
                        where,
                        parameters.toArray(new String[0]),
                        NoteColumns.MODIFIED_DATE
                                + " DESC,"
                                + NoteColumns.ID
                                + " DESC LIMIT "
                                + (limit + 1))) {
            if (cursor == null) {
                return error("QUERY_FAILED");
            }
            while (cursor.moveToNext()) {
                if (notes.length() == limit) {
                    more = true;
                    break;
                }
                long id = cursor.getLong(0);
                allowed.add(id);
                if (recycled) recycledAllowed.add(id);
                String body = cursor.getString(2);
                if (body == null) {
                    body = "";
                }
                notes.put(
                        new JSONObject()
                                .put("id", id)
                                .put("title", cursor.getString(1))
                                .put("preview", body.substring(0, Math.min(body.length(), 160)))
                                .put("tags", tags(cursor.getInt(3))));
            }
        }
        return new JSONObject()
                .put("success", true)
                .put("notes", notes)
                .put("has_more", more)
                .put("recycled", recycled);
    }

    private Row row(long id) {
        return row(id, false);
    }

    private Row row(long id, boolean includeRecycled) {
        if (id <= 0) {
            throw new IllegalArgumentException("Invalid note");
        }
        try (Cursor cursor =
                resolver.query(
                        ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id),
                        concat(
                                new String[] {
                                    NoteColumns.ID,
                                    NoteColumns.VERSION,
                                    NoteColumns.TAGS,
                                    NoteColumns.TITLE,
                                    NoteColumns.SNIPPET
                                },
                                META),
                        (includeRecycled
                                        ? "("
                                                + RecycleBin.ACTIVE
                                                + " OR "
                                                + RecycleBin.RECYCLED
                                                + ")"
                                        : RecycleBin.ACTIVE)
                                + " AND "
                                + NoteColumns.TYPE
                                + "=?",
                        new String[] {String.valueOf(Notes.TYPE_NOTE)},
                        null)) {
            if (cursor == null || !cursor.moveToFirst()) {
                throw new IllegalStateException("Inactive note");
            }
            Row row = new Row();
            row.id = id;
            row.version = cursor.getLong(1);
            row.tags = cursor.getInt(2);
            row.title = cursor.getString(3);
            row.body = cursor.getString(4);
            for (int i = 0; i < META.length; i++) {
                if (cursor.isNull(5 + i)) row.metadata.putNull(META[i]);
                else if (cursor.getType(5 + i) == Cursor.FIELD_TYPE_STRING)
                    row.metadata.put(META[i], cursor.getString(5 + i));
                else row.metadata.put(META[i], cursor.getLong(5 + i));
            }
            if (row.title == null) {
                row.title = "";
            }
            if (row.body == null) {
                row.body = "";
            }
            try (Cursor data =
                    resolver.query(
                            Notes.CONTENT_DATA_URI,
                            new String[] {TextNote.MODE, TextNote.MIND_MAP, DataColumns.ID},
                            DataColumns.NOTE_ID + "=? AND " + DataColumns.MIME_TYPE + "=?",
                            new String[] {String.valueOf(id), TextNote.CONTENT_ITEM_TYPE},
                            null)) {
                if (data != null && data.moveToFirst()) {
                    row.mode = data.getInt(0);
                    row.dataId = data.getLong(2);
                    String map = data.getString(1);
                    row.mindMap = map == null ? "" : map;
                }
            }
            return row;
        }
    }

    private JSONObject read(long id, int offset) throws Exception {
        if (!allowed.contains(id) && id != destinationId) {
            return error("SEARCH_NOTE_FIRST");
        }
        if (!reads.containsKey(id) && reads.size() >= 3 && !current.created.containsKey(id)) {
            return error("READ_LIMIT_NARROW_SCOPE");
        }
        Row note = row(id, recycledAllowed.contains(id));
        allowed.add(id);
        reads.put(id, note);
        if (offset < 0 || offset > note.body.length()) return error("INVALID_OFFSET");
        int end = Math.min(note.body.length(), offset + 3000);
        if (end > 0
                && end < note.body.length()
                && Character.isHighSurrogate(note.body.charAt(end - 1))) {
            end--;
        }
        JSONArray attachments = new JSONArray(), lines = new JSONArray();
        java.util.List<net.micode.notes.model.NoteAttachments.Entry> entries =
                net.micode.notes.model.NoteAttachments.decode(
                        note.metadata.getAsString(NoteColumns.ATTACHMENTS));
        for (int i = 0; i < entries.size(); i++)
            attachments.put(
                    new JSONObject()
                            .put("index", i + 1)
                            .put("name", entries.get(i).name)
                            .put("mime", entries.get(i).mime));
        if (note.mode == 1 && note.body.length() <= 3000) {
            String[] items = note.body.split("\n", -1);
            for (int i = 0; i < items.length; i++)
                lines.put(
                        new JSONObject()
                                .put("line", i + 1)
                                .put("text", items[i])
                                .put(
                                        "checked",
                                        items[i].startsWith("√ ")
                                                ? true
                                                : items[i].startsWith("□ ")
                                                        ? false
                                                        : JSONObject.NULL));
        }
        return new JSONObject()
                .put("success", true)
                .put("id", id)
                .put("title", note.title)
                .put("body", note.body.substring(offset, end))
                .put("offset", offset)
                .put("total_length", note.body.length())
                .put("truncated", offset > 0 || end < note.body.length())
                .put("recycled", number(note, NoteColumns.RECYCLED_DATE) > 0)
                .put("pinned", number(note, NoteColumns.PINNED) > 0)
                .put("folder_id", number(note, NoteColumns.PARENT_ID))
                .put("color", number(note, NoteColumns.BG_COLOR_ID))
                .put("reminder_at_ms", number(note, NoteColumns.ALERTED_DATE))
                .put("attachments", attachments)
                .put("lines", lines)
                .put("version", note.version)
                .put("tags", tags(note.tags))
                .put("checklist", note.mode == TextNote.MODE_CHECK_LIST)
                .put(
                        "mind_map",
                        note.mindMap.isEmpty() ? JSONObject.NULL : new JSONObject(note.mindMap));
    }

    private ContentProviderOperation assertVersion(Row note) {
        return ContentProviderOperation.newAssertQuery(
                        ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, note.id))
                .withSelection(
                        NoteColumns.TYPE
                                + "=0 AND "
                                + NoteColumns.PARENT_ID
                                + "<>"
                                + Notes.ID_TRASH_FOLER
                                + " AND "
                                + NoteColumns.VERSION
                                + "=?",
                        new String[] {String.valueOf(note.version)})
                .withExpectedCount(1)
                .build();
    }

    private JSONObject create(JSONObject args) throws Exception {
        return create(args, 24000);
    }

    public synchronized JSONObject saveReviewedText(String title, String body) throws Exception {
        if (cancelled) {
            return error("CANCELLED");
        }
        return create(
                new JSONObject().put("title", title).put("body", body),
                net.micode.notes.ocr.OcrDraft.MAX_TEXT_LENGTH);
    }

    private JSONObject create(JSONObject args, int bodyLimit) throws Exception {
        String title = args.getString("title"), body = args.getString("body");
        boolean checklist = args.optBoolean("checklist", false);
        int mask = mask(args.optJSONArray("tags"));
        if (title.trim().isEmpty()
                || title.length() > 120
                || body.trim().isEmpty()
                || body.length() > bodyLimit) {
            return error("INVALID_NEW_NOTE");
        }
        if (checklist) {
            for (String line : body.split("\n")) {
                if (!line.trim().isEmpty() && !line.startsWith("□ ") && !line.startsWith("√ ")) {
                    return error("INVALID_CHECKLIST");
                }
            }
        }
        String mindMap = args.optString("_mind_map", "");
        String fingerprint = title + "\n" + body + "\n" + checklist + "\n" + mask + mindMap;
        if (creations.containsKey(fingerprint)) {
            return creations.get(fingerprint);
        }
        if (current.created.size() >= 2) {
            return error("CREATE_LIMIT");
        }
        boolean independentText = reviewedTextCreation && args.optString("_mind_map", "").isEmpty();
        JSONArray sources = independentText ? new JSONArray() : args.optJSONArray("source_ids");
        if (sources == null) {
            sources = new JSONArray();
        }
        if (sources.length() == 0 && (!inputRead || independentText)) {
            // Provenance comes from native read snapshots; the model need not repeat every ID.
            for (long id : reads.keySet()) sources.put(id);
        }
        if (!allowed.isEmpty() && sources.length() == 0 && !inputRead && !independentText) {
            return error("SOURCE_IDS_REQUIRED");
        }
        if (sources.length() > 3) {
            return error("SOURCE_LIMIT");
        }
        if (inputRead && inputBody.length() > 3000 && !independentText) {
            return error("READ_FULL_SOURCE_FIRST");
        }
        ArrayList<ContentProviderOperation> operations = new ArrayList<>();
        for (int i = 0; i < sources.length(); i++) {
            Row source = reads.get(sources.getLong(i));
            if (source == null || (source.body.length() > 3000 && !independentText)) {
                return error("READ_FULL_SOURCE_FIRST");
            }
            operations.add(assertVersion(source));
        }
        ContentValues values = new ContentValues();
        long now = System.currentTimeMillis();
        values.put(NoteColumns.TYPE, Notes.TYPE_NOTE);
        values.put(NoteColumns.PARENT_ID, Notes.ID_ROOT_FOLDER);
        values.put(NoteColumns.TITLE, title);
        values.put(NoteColumns.TAGS, mask);
        values.put(NoteColumns.CREATED_DATE, now);
        values.put(NoteColumns.MODIFIED_DATE, now);
        values.put(NoteColumns.LOCAL_MODIFIED, 1);
        values.put(NoteColumns.WIDGET_ID, -1);
        values.put(NoteColumns.WIDGET_TYPE, -1);
        int index = operations.size();
        operations.add(
                ContentProviderOperation.newInsert(Notes.CONTENT_NOTE_URI)
                        .withValues(values)
                        .build());
        operations.add(
                ContentProviderOperation.newInsert(Notes.CONTENT_DATA_URI)
                        .withValueBackReference(DataColumns.NOTE_ID, index)
                        .withValue(DataColumns.MIME_TYPE, TextNote.CONTENT_ITEM_TYPE)
                        .withValue(DataColumns.CONTENT, body)
                        .withValue(TextNote.MODE, checklist ? TextNote.MODE_CHECK_LIST : 0)
                        .withValue(TextNote.MIND_MAP, mindMap)
                        .build());
        ContentProviderResult[] results = resolver.applyBatch(Notes.AUTHORITY, operations);
        long id = ContentUris.parseId(results[index].uri);
        Row saved = row(id);
        current.created.put(id, saved.version);
        allowed.add(id);
        JSONObject result =
                new JSONObject()
                        .put("success", true)
                        .put("id", id)
                        .put("title", title)
                        .put("saved", true);
        creations.put(fingerprint, result);
        return result;
    }

    private JSONObject merge(JSONObject args) throws Exception {
        long id = args.getLong("id");
        Row previous = reads.get(id);
        if (previous == null) {
            return error("READ_NOTE_FIRST");
        }
        if (protectedNotes.contains(id)) {
            return error("CLOSE_EDITOR_BEFORE_TAGGING");
        }
        int mask = previous.tags | mask(args.getJSONArray("tags"));
        if (mask == previous.tags) {
            return new JSONObject().put("success", true).put("id", id).put("changed", false);
        }
        ArrayList<ContentProviderOperation> operations = new ArrayList<>();
        operations.add(assertVersion(previous));
        ContentValues values = new ContentValues();
        values.put(NoteColumns.TAGS, mask);
        values.put(NoteColumns.LOCAL_MODIFIED, 1);
        values.put(NoteColumns.MODIFIED_DATE, System.currentTimeMillis());
        operations.add(
                ContentProviderOperation.newUpdate(
                                ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id))
                        .withValues(values)
                        .withExpectedCount(1)
                        .build());
        resolver.applyBatch(Notes.AUTHORITY, operations);
        Row after = row(id);
        if (current.edits.containsKey(id)) {
            current.edits.get(id).version = after.version;
        } else if (!current.created.containsKey(id)) {
            Change change = current.tags.get(id);
            if (change == null) {
                change = new Change(previous.tags, after.version);
                change.beforeVersion = previous.version;
                current.tags.put(id, change);
            }
            change.version = after.version;
        } else {
            current.created.put(id, after.version);
        }
        reads.put(id, after);
        return new JSONObject().put("success", true).put("id", id).put("tags", tags(mask));
    }

    private JSONObject update(JSONObject args) throws Exception {
        return update(args, args.has("nodes") && !args.isNull("nodes"));
    }

    private JSONObject update(JSONObject args, boolean mapOnly) throws Exception {
        if (inputRead && inputBody.length() > 3000) return error("READ_FULL_SOURCE_FIRST");
        if (!mapOnly && !originalUpdatesAllowed) {
            return error("ORIGINAL_UPDATE_NEEDS_USER_CHOICE");
        }
        long id = args.getLong("id");
        if (destinationId > 0 && ("new".equals(destinationMode) || id != destinationId))
            return error("DESTINATION_MISMATCH");
        Row before = reads.get(id);
        if (before == null) {
            return error("READ_NOTE_FIRST");
        }
        if (protectedNotes.contains(id)) {
            return error("CLOSE_EDITOR_BEFORE_TAGGING");
        }
        String mode = args.getString("mode");
        if (!"append".equals(mode) && !"replace".equals(mode)) {
            return error("INVALID_UPDATE");
        }
        boolean append = "append".equals(mode), checklist = args.optBoolean("checklist", false);
        if (before.body.length() > 3000 && (!append || mapOnly))
            return error("READ_FULL_SOURCE_FIRST");
        if (!mapOnly
                && destinationId == id
                && ("append".equals(destinationMode) || "replace".equals(destinationMode))
                && !destinationMode.equals(mode)) return error("DESTINATION_MISMATCH");
        if (!mapOnly && !append && before.mode == TextNote.MODE_CHECK_LIST) {
            return error("CHECKLIST_REPLACE_USE_NEW");
        }
        String body = args.optString("body", ""), mindMap = before.mindMap;
        if (args.has("nodes") && !args.isNull("nodes")) {
            if (append || checklist) {
                return error("INVALID_UPDATE");
            }
            net.micode.notes.model.MindMap map =
                    net.micode.notes.model.MindMap.parse(
                            new JSONObject()
                                    .put("version", 1)
                                    .put("nodes", args.getJSONArray("nodes"))
                                    .toString());
            mindMap = map.json();
            body = before.body;
        }
        if (!mapOnly && (body.trim().isEmpty() || body.length() > 24000)) {
            return error("INVALID_UPDATE");
        }
        if (checklist && !mapOnly) {
            for (String line : body.split("\n")) {
                if (!line.trim().isEmpty() && !line.startsWith("□ ") && !line.startsWith("√ ")) {
                    return error("INVALID_CHECKLIST");
                }
            }
        }
        String title =
                !mapOnly && destinationId != id && args.has("title") && !args.isNull("title")
                        ? args.getString("title")
                        : before.title;
        if (title.length() > 120) {
            return error("INVALID_UPDATE");
        }
        String fingerprint =
                id + "/" + mode + "/" + title + "/" + body + "/" + checklist + "/" + mindMap;
        if (updates.containsKey(fingerprint)) {
            return updates.get(fingerprint);
        }
        if (append) {
            body = before.body.isEmpty() ? body : before.body + "\n\n" + body;
        }
        int newMode =
                mapOnly
                        ? before.mode
                        : checklist || append && before.mode == TextNote.MODE_CHECK_LIST
                                ? TextNote.MODE_CHECK_LIST
                                : 0;
        ArrayList<ContentProviderOperation> operations = new ArrayList<>();
        operations.add(assertVersion(before));
        operations.add(
                ContentProviderOperation.newUpdate(
                                ContentUris.withAppendedId(Notes.CONTENT_DATA_URI, before.dataId))
                        .withSelection(
                                DataColumns.NOTE_ID + "=? AND " + DataColumns.MIME_TYPE + "=?",
                                new String[] {String.valueOf(id), TextNote.CONTENT_ITEM_TYPE})
                        .withValue(DataColumns.CONTENT, body)
                        .withValue(TextNote.MODE, newMode)
                        .withValue(TextNote.MIND_MAP, mindMap)
                        .withExpectedCount(1)
                        .build());
        ContentValues values = new ContentValues();
        values.put(NoteColumns.TITLE, title);
        values.put(NoteColumns.LOCAL_MODIFIED, 1);
        values.put(NoteColumns.MODIFIED_DATE, System.currentTimeMillis());
        operations.add(
                ContentProviderOperation.newUpdate(
                                ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id))
                        .withValues(values)
                        .withExpectedCount(1)
                        .build());
        resolver.applyBatch(Notes.AUTHORITY, operations);
        Row after = row(id);
        if (current.created.containsKey(id)) {
            current.created.put(id, after.version);
        } else {
            EditChange edit = current.edits.get(id);
            if (edit == null) {
                Row original = before.copy();
                Change tags = current.tags.remove(id);
                if (tags != null) {
                    original.tags = tags.oldTags;
                    original.version = tags.beforeVersion;
                }
                edit = new EditChange(original, after.version);
                current.edits.put(id, edit);
            }
            edit.version = after.version;
        }
        reads.put(id, after);
        JSONObject result =
                new JSONObject()
                        .put("success", true)
                        .put("updated", true)
                        .put("id", id)
                        .put("title", after.title);
        updates.put(fingerprint, result);
        return result;
    }

    public synchronized boolean undo() {
        if (!canUndo()) {
            return false;
        }
        ArrayList<ContentProviderOperation> operations = new ArrayList<>();
        Frame undo = journal.get(journal.size() - 1);
        try {
            for (Map.Entry<Long, Long> entry : undo.created.entrySet()) {
                if (protectedNotes.contains(entry.getKey())) {
                    return false;
                }
                operations.add(
                        ContentProviderOperation.newDelete(
                                        ContentUris.withAppendedId(
                                                Notes.CONTENT_NOTE_URI, entry.getKey()))
                                .withSelection(
                                        RecycleBin.ACTIVE + " AND " + NoteColumns.VERSION + "=?",
                                        new String[] {String.valueOf(entry.getValue())})
                                .withExpectedCount(1)
                                .build());
            }
            for (Map.Entry<Long, Change> entry : undo.tags.entrySet()) {
                if (protectedNotes.contains(entry.getKey())) {
                    return false;
                }
                ContentValues values = new ContentValues();
                values.put(NoteColumns.TAGS, entry.getValue().oldTags);
                values.put(NoteColumns.LOCAL_MODIFIED, 1);
                values.put(NoteColumns.MODIFIED_DATE, System.currentTimeMillis());
                operations.add(
                        ContentProviderOperation.newUpdate(
                                        ContentUris.withAppendedId(
                                                Notes.CONTENT_NOTE_URI, entry.getKey()))
                                .withValues(values)
                                .withSelection(
                                        RecycleBin.ACTIVE + " AND " + NoteColumns.VERSION + "=?",
                                        new String[] {String.valueOf(entry.getValue().version)})
                                .withExpectedCount(1)
                                .build());
            }
            for (Map.Entry<Long, EditChange> entry : undo.edits.entrySet()) {
                long id = entry.getKey();
                EditChange edit = entry.getValue();
                if (protectedNotes.contains(id)) {
                    return false;
                }
                Row expected = edit.before.copy();
                expected.version = edit.version;
                operations.add(assertVersion(expected));
                operations.add(
                        ContentProviderOperation.newUpdate(
                                        ContentUris.withAppendedId(
                                                Notes.CONTENT_DATA_URI, edit.before.dataId))
                                .withValue(DataColumns.CONTENT, edit.before.body)
                                .withValue(TextNote.MODE, edit.before.mode)
                                .withValue(TextNote.MIND_MAP, edit.before.mindMap)
                                .withExpectedCount(1)
                                .build());
                ContentValues values = new ContentValues();
                values.putAll(edit.before.metadata);
                if (number(edit.before, NoteColumns.PARENT_ID) > 0
                        && !validFolder(number(edit.before, NoteColumns.PARENT_ID)))
                    values.put(NoteColumns.PARENT_ID, 0);
                values.put(NoteColumns.TITLE, edit.before.title);
                values.put(NoteColumns.TAGS, edit.before.tags);
                values.put(NoteColumns.LOCAL_MODIFIED, 1);
                values.put(NoteColumns.MODIFIED_DATE, System.currentTimeMillis());
                operations.add(
                        ContentProviderOperation.newUpdate(
                                        ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id))
                                .withValues(values)
                                .withExpectedCount(1)
                                .build());
            }
            resolver.applyBatch(Notes.AUTHORITY, operations);
            journal.remove(journal.size() - 1);
            for (Map.Entry<Long, Change> entry : undo.tags.entrySet()) {
                advanceVersions(
                        entry.getKey(),
                        entry.getValue().beforeVersion,
                        row(entry.getKey(), true).version);
            }
            for (Map.Entry<Long, EditChange> entry : undo.edits.entrySet()) {
                advanceVersions(
                        entry.getKey(),
                        entry.getValue().before.version,
                        row(entry.getKey(), true).version);
            }
            return true;
        } catch (Exception failure) {
            return false;
        }
    }

    private void advanceVersions(long id, long expected, long version) {
        for (Frame frame : journal) {
            Long created = frame.created.get(id);
            if (created != null && created == expected) {
                frame.created.put(id, version);
            }
            Change tags = frame.tags.get(id);
            if (tags != null && tags.version == expected) {
                tags.version = version;
            }
            EditChange edit = frame.edits.get(id);
            if (edit != null && edit.version == expected) {
                edit.version = version;
            }
        }
    }

    private static String[] concat(String[] a, String[] b) {
        String[] out = new String[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static long number(Row row, String key) {
        Long value = row.metadata.getAsLong(key);
        return value == null ? 0 : value;
    }

    private boolean validFolder(long id) {
        if (id == 0) return true;
        if (id < 0) return false;
        try (Cursor c =
                resolver.query(
                        ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id),
                        new String[] {NoteColumns.ID},
                        RecycleBin.ACTIVE + " AND " + NoteColumns.TYPE + "=1",
                        null,
                        null)) {
            return c != null && c.moveToFirst();
        }
    }

    private JSONObject listFolders() throws Exception {
        JSONArray out = new JSONArray();
        boolean more = false;
        try (Cursor c =
                resolver.query(
                        Notes.CONTENT_NOTE_URI,
                        new String[] {NoteColumns.ID, NoteColumns.SNIPPET, NoteColumns.PARENT_ID},
                        RecycleBin.ACTIVE
                                + " AND "
                                + NoteColumns.TYPE
                                + "=1 AND "
                                + NoteColumns.ID
                                + ">0",
                        null,
                        NoteColumns.ID + " ASC LIMIT 51")) {
            if (c == null) return error("QUERY_FAILED");
            while (c.moveToNext()) {
                if (out.length() == 50) {
                    more = true;
                    break;
                }
                long id = c.getLong(0);
                folders.add(id);
                out.put(
                        new JSONObject()
                                .put("id", id)
                                .put("name", c.getString(1))
                                .put("parent_id", c.getLong(2)));
            }
        }
        return new JSONObject()
                .put("success", true)
                .put("folders", out)
                .put("root_id", 0)
                .put("has_more", more);
    }

    public static final class Proposal {
        public final String token = java.util.UUID.randomUUID().toString(),
                kind,
                title,
                summary,
                beforeText,
                afterText;
        public final long id;
        public final boolean offerNew;
        private final Row before;
        private final ContentValues values;
        private final String body, map;
        private final int mode;
        private final boolean textChanged;

        private Proposal(
                String kind,
                Row before,
                ContentValues values,
                String body,
                String map,
                int mode,
                boolean textChanged,
                String summary) {
            this.kind = kind;
            this.id = before.id;
            this.title = before.title;
            this.before = before.copy();
            this.values = new ContentValues(values);
            this.body = body;
            this.map = map;
            this.mode = mode;
            this.textChanged = textChanged;
            this.summary = summary;
            offerNew =
                    kind.equals("body") && before.body.length() <= 3000 && !body.trim().isEmpty();
            beforeText = textChanged ? before.body : propertiesText(before);
            afterText = textChanged ? body : summary;
        }
    }

    private static String propertiesText(Row r) {
        java.util.ArrayList<String> labels = new java.util.ArrayList<>();
        String[] names = {"学习", "工作", "生活", "会议", "待办", "想法", "资料", "重要"};
        for (int i = 0; i < names.length; i++) if ((r.tags & (1 << i)) != 0) labels.add(names[i]);
        long alert = number(r, NoteColumns.ALERTED_DATE);
        String reminder =
                alert == 0
                        ? "无"
                        : new java.text.SimpleDateFormat(
                                        "yyyy-MM-dd HH:mm z", java.util.Locale.CHINA)
                                .format(new java.util.Date(alert));
        int color = (int) number(r, NoteColumns.BG_COLOR_ID);
        String[] colors = {"黄色", "蓝色", "白色", "绿色", "红色"};
        return "标题："
                + r.title
                + "\n置顶："
                + (number(r, NoteColumns.PINNED) > 0 ? "是" : "否")
                + "\n标签："
                + (labels.isEmpty() ? "无" : android.text.TextUtils.join("、", labels))
                + "\n文件夹：#"
                + number(r, NoteColumns.PARENT_ID)
                + "\n背景："
                + (color >= 0 && color < 5 ? colors[color] : "默认")
                + "\n提醒："
                + reminder;
    }

    public synchronized boolean needsReview(String name, JSONObject args) {
        if (name.equals("update_note"))
            return "replace".equals(args.optString("mode")) && (!args.has("nodes") || args.isNull("nodes"));
        if (name.equals("create_note")) return "replace".equals(destinationMode);
        return name.equals("set_note_properties")
                || name.equals("edit_checklist_item")
                || name.equals("edit_note_text")
                || name.equals("remove_attachment")
                || name.equals("delete_note")
                || name.equals("restore_note")
                || name.equals("remove_mind_map");
    }

    public synchronized Proposal prepare(String name, JSONObject args) throws Exception {
        long id = args.optLong("id", 0);
        if (name.equals("create_note")) id = mapTarget(args);
        Row before = reads.get(id);
        if (before == null) throw new IllegalArgumentException("READ_NOTE_FIRST");
        if (protectedNotes.contains(id))
            throw new IllegalArgumentException("CLOSE_EDITOR_BEFORE_TAGGING");
        if (row(id, true).version != before.version)
            throw new IllegalArgumentException("NOTE_CHANGED");
        if (number(before, NoteColumns.RECYCLED_DATE) > 0 && !name.equals("restore_note"))
            throw new IllegalArgumentException("RESTORE_NOTE_FIRST");
        ContentValues values = new ContentValues();
        String body = before.body, map = before.mindMap, kind = "properties", summary = "";
        int mode = before.mode;
        boolean textChanged = false;
        switch (name) {
            case "update_note":
            case "create_note":
                if (before.body.length() > 3000)
                    throw new IllegalArgumentException("READ_FULL_SOURCE_FIRST");
                if (before.mode == 1 && !(originalUpdatesAllowed && "replace".equals(destinationMode)
                        && destinationId == before.id))
                    throw new IllegalArgumentException("USE_CHECKLIST_TOOL");
                body = args.getString("body");
                mode = args.optBoolean("checklist", false) ? 1 : 0;
                kind = "body";
                textChanged = true;
                summary = "采用后更新原便签正文，保留导图与附件。";
                if (name.equals("update_note") && args.has("title") && !args.isNull("title"))
                    values.put(NoteColumns.TITLE, args.getString("title"));
                break;
            case "edit_note_text":
                if (before.mode == 1) throw new IllegalArgumentException("USE_CHECKLIST_TOOL");
                String find = args.getString("find"), replacement = args.getString("replacement");
                if (find.isEmpty() || find.length() > 1200 || replacement.length() > 4000)
                    throw new IllegalArgumentException("INVALID_TEXT_EDIT");
                int first = body.indexOf(find);
                if (first < 0) throw new IllegalArgumentException("TEXT_NOT_FOUND");
                if (!args.optBoolean("replace_all")
                        && body.indexOf(find, first + find.length()) >= 0)
                    throw new IllegalArgumentException("TEXT_MATCH_AMBIGUOUS");
                body =
                        args.optBoolean("replace_all")
                                ? body.replace(find, replacement)
                                : body.substring(0, first)
                                        + replacement
                                        + body.substring(first + find.length());
                kind = "body";
                textChanged = true;
                summary = "仅修改精确匹配的文字，保留其余内容。";
                break;
            case "edit_checklist_item":
                if (before.mode != 1) throw new IllegalArgumentException("NOT_A_CHECKLIST");
                String[] lines = body.split("\n", -1);
                int line = args.getInt("line") - 1;
                if (line < 0
                        || line >= lines.length
                        || !(lines[line].startsWith("□ ") || lines[line].startsWith("√ ")))
                    throw new IllegalArgumentException("INVALID_CHECKLIST_LINE");
                boolean remove = args.optBoolean("remove");
                if (remove) {
                    java.util.ArrayList<String> kept =
                            new java.util.ArrayList<>(java.util.Arrays.asList(lines));
                    kept.remove(line);
                    body = android.text.TextUtils.join("\n", kept);
                } else {
                    String text =
                            args.has("text") && !args.isNull("text")
                                    ? args.getString("text")
                                    : lines[line].substring(2);
                    if (text.trim().isEmpty()
                            || text.contains("\n")
                            || text.contains("\r")
                            || text.length() > 1000)
                        throw new IllegalArgumentException("INVALID_CHECKLIST_LINE");
                    boolean checked =
                            args.has("checked") && !args.isNull("checked")
                                    ? args.getBoolean("checked")
                                    : lines[line].startsWith("√ ");
                    lines[line] = (checked ? "√ " : "□ ") + text;
                    body = android.text.TextUtils.join("\n", lines);
                }
                kind = "checklist";
                textChanged = true;
                summary = (remove ? "删除" : "更新") + "清单第" + (line + 1) + "行；其他事项及勾选状态保留。";
                break;
            case "set_note_properties":
                if (args.has("title")) {
                    String title = args.getString("title");
                    if (title.length() > 120) throw new IllegalArgumentException("INVALID_TITLE");
                    values.put(NoteColumns.TITLE, title);
                    summary += "标题 → " + title + "\n";
                }
                if (args.has("tags")) {
                    int tags = mask(args.getJSONArray("tags"));
                    values.put(NoteColumns.TAGS, tags);
                    summary += "标签 → " + args.getJSONArray("tags") + "\n";
                }
                if (args.has("pinned")) {
                    boolean pinned = args.getBoolean("pinned");
                    values.put(NoteColumns.PINNED, pinned ? 1 : 0);
                    summary += (pinned ? "置顶" : "取消置顶") + "\n";
                }
                if (args.has("folder_id")) {
                    long folder = args.getLong("folder_id");
                    if (folder < 0
                            || folder > 0 && !folders.contains(folder)
                            || !validFolder(folder))
                        throw new IllegalArgumentException("LIST_VALID_FOLDER_FIRST");
                    values.put(NoteColumns.PARENT_ID, folder);
                    summary += "移到文件夹 #" + folder + "\n";
                }
                if (args.has("color")) {
                    String color = args.getString("color");
                    int value =
                            java.util.Arrays.asList("yellow", "blue", "white", "green", "red")
                                    .indexOf(color);
                    if (value < 0) throw new IllegalArgumentException("INVALID_COLOR");
                    values.put(NoteColumns.BG_COLOR_ID, value);
                    summary +=
                            "背景 → "
                                    + java.util.Arrays.asList("黄色", "蓝色", "白色", "绿色", "红色")
                                            .get(value)
                                    + "\n";
                }
                if (args.has("reminder_at")) {
                    long at =
                            args.isNull("reminder_at")
                                    ? 0
                                    : parseReminder(args.getString("reminder_at"));
                    values.put(NoteColumns.ALERTED_DATE, at);
                    summary += at == 0 ? "清除提醒\n" : "提醒 → " + args.getString("reminder_at") + "\n";
                }
                if (values.size() == 0) throw new IllegalArgumentException("EMPTY_PROPERTY_CHANGE");
                break;
            case "remove_attachment":
                java.util.ArrayList<net.micode.notes.model.NoteAttachments.Entry> entries =
                        net.micode.notes.model.NoteAttachments.decode(
                                before.metadata.getAsString(NoteColumns.ATTACHMENTS));
                int index = args.getInt("index") - 1;
                if (index < 0 || index >= entries.size())
                    throw new IllegalArgumentException("INVALID_ATTACHMENT_INDEX");
                String removed = entries.remove(index).name;
                values.put(
                        NoteColumns.ATTACHMENTS,
                        net.micode.notes.model.NoteAttachments.encode(entries));
                kind = "attachment";
                summary = "解除附件关联：" + removed + "\n原始文件保留，便签正文不变。";
                break;
            case "remove_mind_map":
                map = "";
                kind = "map";
                textChanged = true;
                summary = "移除导图结构，保留原正文、标题和附件。";
                break;
            case "delete_note":
                values.put(NoteColumns.RECYCLE_PARENT_ID, number(before, NoteColumns.PARENT_ID));
                values.put(NoteColumns.RECYCLED_DATE, Math.max(1, System.currentTimeMillis()));
                values.put(NoteColumns.RECYCLE_GROUP, "");
                values.put(NoteColumns.PARENT_ID, Notes.ID_RECYCLE_FOLDER);
                kind = "delete";
                summary = "将《" + before.title + "》#" + id + "移入回收站。正文、导图和附件关联保留，可以撤销或恢复。";
                break;
            case "restore_note":
                if (number(before, NoteColumns.RECYCLED_DATE) <= 0)
                    throw new IllegalArgumentException("NOT_RECYCLED");
                long parent = number(before, NoteColumns.RECYCLE_PARENT_ID);
                if (!validFolder(parent)) parent = 0;
                values.put(NoteColumns.PARENT_ID, parent);
                values.put(NoteColumns.RECYCLED_DATE, 0);
                values.put(NoteColumns.RECYCLE_PARENT_ID, 0);
                values.put(NoteColumns.RECYCLE_GROUP, "");
                int widget = (int) number(before, NoteColumns.WIDGET_ID);
                if (widget > 0) {
                    try (Cursor c =
                            resolver.query(
                                    Notes.CONTENT_NOTE_URI,
                                    new String[] {NoteColumns.ID},
                                    RecycleBin.ACTIVE
                                            + " AND "
                                            + NoteColumns.WIDGET_ID
                                            + "=? AND "
                                            + NoteColumns.ID
                                            + "<>?",
                                    new String[] {String.valueOf(widget), String.valueOf(id)},
                                    null)) {
                        if (c != null && c.moveToFirst()) {
                            values.put(NoteColumns.WIDGET_ID, 0);
                            values.put(NoteColumns.WIDGET_TYPE, Notes.TYPE_WIDGET_INVALIDE);
                        }
                    }
                }
                kind = "restore";
                summary = "恢复《" + before.title + "》#" + id + "，目标文件夹 #" + parent + "。";
                break;
            default:
                throw new IllegalArgumentException("UNSUPPORTED_PROPOSAL");
        }
        if (textChanged && body.length() > 60000)
            throw new IllegalArgumentException("TEXT_TOO_LONG");
        if (mode == 1 && kind.equals("body"))
            for (String line : body.split("\n"))
                if (!line.trim().isEmpty() && !line.startsWith("□ ") && !line.startsWith("√ "))
                    throw new IllegalArgumentException("INVALID_CHECKLIST");
        if (destinationId > 0 && id != destinationId && !name.equals("restore_note"))
            throw new IllegalArgumentException("DESTINATION_MISMATCH");
        if (destinationMode.equals("new") && kind.equals("body"))
            throw new IllegalArgumentException("DESTINATION_MISMATCH");
        Proposal proposal =
                new Proposal(kind, before, values, body, map, mode, textChanged, summary);
        proposals.clear();
        proposals.put(proposal.token, proposal);
        return proposal;
    }

    private static long parseReminder(String input) throws Exception {
        if (!input.matches(
                "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(Z|[+-][0-9]{2}:[0-9]{2})"))
            throw new IllegalArgumentException("INVALID_REMINDER");
        String value =
                input.endsWith("Z")
                        ? input.substring(0, input.length() - 1) + "+0000"
                        : input.substring(0, input.length() - 3)
                                + input.substring(input.length() - 2);
        java.text.SimpleDateFormat format =
                new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", java.util.Locale.US);
        format.setLenient(false);
        java.text.ParsePosition position = new java.text.ParsePosition(0);
        java.util.Date date = format.parse(value, position);
        long at = date == null ? 0 : date.getTime();
        if (position.getIndex() != value.length()
                || at <= System.currentTimeMillis()
                || at > System.currentTimeMillis() + 157680000000L)
            throw new IllegalArgumentException("INVALID_REMINDER");
        return at;
    }

    public synchronized JSONObject applyProposal(Proposal proposal, boolean asNew) {
        if (cancelled || proposal == null || proposals.get(proposal.token) != proposal)
            return error("PROPOSAL_EXPIRED");
        try {
            if (protectedNotes.contains(proposal.id)) return error("CLOSE_EDITOR_BEFORE_TAGGING");
            if (row(proposal.id, true).version != proposal.before.version)
                return error("NOTE_CHANGED");
            JSONObject result;
            if (asNew) {
                if (!proposal.offerNew) return error("NEW_NOT_AVAILABLE");
                long previousId = destinationId;
                String previousMode = destinationMode;
                destinationId = 0;
                destinationMode = "new";
                try {
                    String title =
                            proposal.values.containsKey(NoteColumns.TITLE)
                                    ? proposal.values.getAsString(NoteColumns.TITLE)
                                    : proposal.title;
                    if (title.isEmpty()) title = "便签";
                    title = title.substring(0, Math.min(110, title.length())) + "（参考版）";
                    result =
                            create(
                                    new JSONObject()
                                            .put("title", title)
                                            .put("body", proposal.body)
                                            .put("checklist", proposal.mode == 1)
                                            .put("tags", tags(proposal.before.tags))
                                            .put("source_ids", new JSONArray().put(proposal.id))
                                            .put("_mind_map", proposal.map));
                } finally {
                    destinationId = previousId;
                    destinationMode = previousMode;
                }
            } else {
                ArrayList<ContentProviderOperation> operations = new ArrayList<>();
                operations.add(assertVersion(proposal.before));
                if (proposal.textChanged) {
                    operations.add(
                            ContentProviderOperation.newUpdate(
                                            ContentUris.withAppendedId(
                                                    Notes.CONTENT_DATA_URI, proposal.before.dataId))
                                    .withValue(DataColumns.CONTENT, proposal.body)
                                    .withValue(TextNote.MODE, proposal.mode)
                                    .withValue(TextNote.MIND_MAP, proposal.map)
                                    .withExpectedCount(1)
                                    .build());
                }
                ContentValues values = new ContentValues(proposal.values);
                values.put(NoteColumns.LOCAL_MODIFIED, 1);
                values.put(NoteColumns.MODIFIED_DATE, System.currentTimeMillis());
                Long parent = values.getAsLong(NoteColumns.PARENT_ID);
                if (parent != null && parent >= 0) {
                    if (!validFolder(parent)) return error("FOLDER_CHANGED");
                    if (parent > 0)
                        operations.add(
                                ContentProviderOperation.newAssertQuery(
                                                ContentUris.withAppendedId(
                                                        Notes.CONTENT_NOTE_URI, parent))
                                        .withSelection(
                                                RecycleBin.ACTIVE
                                                        + " AND "
                                                        + NoteColumns.TYPE
                                                        + "=1",
                                                null)
                                        .withExpectedCount(1)
                                        .build());
                }
                operations.add(
                        ContentProviderOperation.newUpdate(
                                        ContentUris.withAppendedId(
                                                Notes.CONTENT_NOTE_URI, proposal.id))
                                .withValues(values)
                                .withExpectedCount(1)
                                .build());
                resolver.applyBatch(Notes.AUTHORITY, operations);
                Row after = row(proposal.id, true);
                recordEdit(proposal.before, after);
                reads.put(proposal.id, after);
                result =
                        new JSONObject()
                                .put("success", true)
                                .put("updated", true)
                                .put("id", after.id)
                                .put("title", after.title)
                                .put("deleted", proposal.kind.equals("delete"))
                                .put("restored", proposal.kind.equals("restore"));
            }
            if (result.optBoolean("success")) proposals.remove(proposal.token);
            return result;
        } catch (Exception failure) {
            return error("NOTE_OPERATION_FAILED");
        }
    }

    public synchronized void dismissProposal(Proposal proposal) {
        if (proposal != null) proposals.remove(proposal.token);
    }

    private void recordEdit(Row before, Row after) {
        if (current.created.containsKey(before.id)) {
            current.created.put(before.id, after.version);
            return;
        }
        EditChange edit = current.edits.get(before.id);
        if (edit == null) {
            Row original = before.copy();
            Change previousTags = current.tags.remove(before.id);
            if (previousTags != null) {
                original.tags = previousTags.oldTags;
                original.version = previousTags.beforeVersion;
            }
            edit = new EditChange(original, after.version);
            current.edits.put(before.id, edit);
        }
        edit.version = after.version;
    }

    private static int mask(JSONArray tags) throws Exception {
        int result = 0;
        if (tags == null) {
            return 0;
        }
        if (tags.length() > 8) {
            throw new IllegalArgumentException("Too many tags");
        }
        for (int i = 0; i < tags.length(); i++) {
            int bit = 0;
            for (int j = 0; j < TAGS.length; j++) {
                if (TAGS[j].equals(tags.getString(i))) {
                    bit = 1 << j;
                }
            }
            if (bit == 0) {
                throw new IllegalArgumentException("Unknown tag");
            }
            result |= bit;
        }
        return result;
    }

    private static JSONArray tags(int mask) {
        JSONArray out = new JSONArray();
        for (int i = 0; i < TAGS.length; i++) {
            if ((mask & (1 << i)) != 0) {
                out.put(TAGS[i]);
            }
        }
        return out;
    }

    private static JSONObject error(String code) {
        try {
            return new JSONObject().put("success", false).put("error", code);
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
