package net.micode.notes.ai;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;

import net.micode.notes.R;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.model.RecycleBin;
import net.micode.notes.tool.NotePreview;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Native exact-title resolution and paginated disambiguation. A model cannot pick a target ID. */
final class AgentWriteTarget {
    static final class Item {
        final long id, modified;
        final String title, folder, preview;
        Item(long id, String title, String folder, String preview, long modified) {
            this.id = id; this.title = title; this.folder = folder; this.preview = preview; this.modified = modified;
        }
    }

    final List<Item> items = new ArrayList<>();
    private final String questionId = "target_" + UUID.randomUUID();
    private int page;

    AgentWriteTarget(ContentResolver resolver, String requestedTitle) {
        Map<Long, String> folders = new HashMap<>();
        try (Cursor cursor = resolver.query(Notes.CONTENT_NOTE_URI,
                new String[] {NoteColumns.ID, NoteColumns.SNIPPET},
                RecycleBin.ACTIVE + " AND " + NoteColumns.TYPE + "=?",
                new String[] {String.valueOf(Notes.TYPE_FOLDER)}, null)) {
            if (cursor == null) throw new IllegalStateException("Target query failed");
            while (cursor.moveToNext()) folders.put(cursor.getLong(0), cursor.getString(1));
        }
        try (Cursor cursor = resolver.query(Notes.CONTENT_NOTE_URI,
                new String[] {NoteColumns.ID, NoteColumns.TITLE, NoteColumns.SNIPPET,
                        NoteColumns.PARENT_ID, NoteColumns.MODIFIED_DATE},
                RecycleBin.ACTIVE + " AND " + NoteColumns.TYPE + "=?",
                new String[] {String.valueOf(Notes.TYPE_NOTE)}, NoteColumns.ID + " ASC")) {
            if (cursor == null) throw new IllegalStateException("Target query failed");
            while (cursor.moveToNext()) {
                // Match the displayed title, including the body fallback for untitled notes.
                String title = NotePreview.title(cursor.getString(1), cursor.getString(2));
                if (requestedTitle.isEmpty() || requestedTitle.equals(title)) {
                    items.add(new Item(cursor.getLong(0), title, folders.get(cursor.getLong(3)),
                            NotePreview.excerpt(cursor.getString(2), 24), cursor.getLong(4)));
                }
            }
        }
    }

    AgentQuestion question(Context context) throws Exception {
        JSONArray choices = new JSONArray();
        SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault());
        for (int i = page * 2; i < Math.min(items.size(), page * 2 + 2); i++) {
            Item item = items.get(i);
            String title = item.title.isEmpty() ? context.getString(R.string.agent_target_untitled) : item.title;
            choices.put(new JSONObject().put("id", "note_" + item.id)
                    .put("label", NotePreview.excerpt(title, 24))
                    .put("description", context.getString(R.string.agent_target_description,
                            item.folder == null ? context.getString(R.string.agent_target_home)
                                    : NotePreview.excerpt(item.folder, 16),
                            date.format(new java.util.Date(item.modified)), item.preview)));
        }
        if (page > 0) choices.put(option("previous", context.getString(R.string.agent_target_previous)));
        if ((page + 1) * 2 < items.size()) choices.put(option("next", context.getString(R.string.agent_target_next)));
        choices.put(option("cancel", context.getString(android.R.string.cancel)));
        return new AgentQuestion(questionId + "_" + page, new JSONObject()
                .put("question", context.getString(R.string.agent_select_write_target))
                .put("options", choices));
    }

    /** Navigation returns null. Only a currently visible, validated note choice returns an item. */
    Item choose(AgentQuestion question, java.util.Set<String> selected, String extra) throws Exception {
        if (!question.callId.equals(questionId + "_" + page))
            throw new IllegalArgumentException("Stale target page");
        question.answer(selected, extra);
        if (selected.size() != 1 || !extra.trim().isEmpty()) throw new IllegalArgumentException("Select target");
        String choice = selected.iterator().next();
        if (choice.equals("next")) { page++; return null; }
        if (choice.equals("previous")) { page--; return null; }
        for (int i = page * 2; i < Math.min(items.size(), page * 2 + 2); i++) {
            Item item = items.get(i);
            if (choice.equals("note_" + item.id)) return item;
        }
        throw new IllegalArgumentException("Stale target selection");
    }

    private static JSONObject option(String id, String label) throws Exception {
        return new JSONObject().put("id", id).put("label", label);
    }
}
