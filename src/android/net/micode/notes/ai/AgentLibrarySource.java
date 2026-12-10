package net.micode.notes.ai;

import android.content.ContentResolver;
import android.database.Cursor;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.model.RecycleBin;
import net.micode.notes.tool.NotePreview;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Reads saved notes in every folder; folders and recycled/sync-deleted rows are excluded. */
public final class AgentLibrarySource implements AgentLibraryScan.Source {
    private final Cursor cursor;
    private final SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US);

    public AgentLibrarySource(ContentResolver resolver) {
        cursor = resolver.query(Notes.CONTENT_NOTE_URI,
                new String[] {NoteColumns.ID, NoteColumns.TITLE, NoteColumns.SNIPPET,
                        NoteColumns.CREATED_DATE, NoteColumns.MODIFIED_DATE},
                RecycleBin.ACTIVE + " AND " + NoteColumns.TYPE + "=?",
                new String[] {String.valueOf(Notes.TYPE_NOTE)}, NoteColumns.ID + " ASC");
        if (cursor == null) throw new IllegalStateException("Library query failed");
    }

    @Override public int total() { return cursor.getCount(); }

    @Override public AgentLibraryScan.Note next() {
        if (!cursor.moveToNext()) return null;
        String body = cursor.getString(2);
        return new AgentLibraryScan.Note(cursor.getLong(0), NotePreview.title(cursor.getString(1), body), body,
                date.format(new Date(cursor.getLong(3))), date.format(new Date(cursor.getLong(4))));
    }

    @Override public void close() { cursor.close(); }
}
