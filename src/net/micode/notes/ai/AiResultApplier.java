package net.micode.notes.ai;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.database.Cursor;
import android.text.TextUtils;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.Notes.TextNote;
import net.micode.notes.model.RecycleBin;
import net.micode.notes.model.WorkingNote;

public final class AiResultApplier {
    private AiResultApplier() { }
    public static long version(ContentResolver resolver, long id) {
        if (id <= 0) { return -1; }
        try (Cursor cursor = resolver.query(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id),
                new String[] {NoteColumns.VERSION}, RecycleBin.ACTIVE + " AND " + NoteColumns.TYPE + "=?",
                new String[] {String.valueOf(Notes.TYPE_NOTE)}, null)) {
            if (cursor == null || !cursor.moveToFirst()) { throw new IllegalStateException("Inactive AI source"); }
            return cursor.getLong(0);
        }
    }
    public static boolean matches(ContentResolver resolver, WorkingNote note, AiSessionStore.Session source) {
        try {
            return note.getNoteId() == source.noteId && note.getTags() == source.tags
                    && TextUtils.equals(note.getTitle(), source.title)
                    && TextUtils.equals(note.getContent(), source.body)
                    && (note.getCheckListMode() == TextNote.MODE_CHECK_LIST) == source.checklist
                    && version(resolver, source.noteId) == source.version;
        } catch (RuntimeException error) { return false; }
    }
    /** Mode listeners read the old view; assign content after they finish. */
    public static void apply(WorkingNote note, AiSessionStore.Selection selection, boolean append) {
        if (selection.useBody && !append && note.getCheckListMode() == TextNote.MODE_CHECK_LIST) {
            throw new IllegalArgumentException("Use a new note for checklist replacement");
        }
        if (selection.useBody) {
            String old = note.getContent() == null ? "" : note.getContent();
            // Replacing an existing checklist could erase completed tasks: use a new note instead.
            boolean checklist = selection.checklist || (append && note.getCheckListMode() == TextNote.MODE_CHECK_LIST);
            note.setCheckListMode(checklist ? TextNote.MODE_CHECK_LIST : 0);
            String body = selection.body;
            note.setWorkingText(append && !old.isEmpty() ? old + "\n\n" + body : body);
        }
        if (selection.useTitle) { note.setTitle(selection.title); }
        note.setTags(note.getTags() | selection.tags);
    }
}
