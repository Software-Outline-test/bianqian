package net.micode.notes;

import android.content.ContentUris;
import android.content.ContentValues;

import net.micode.notes.ai.AgentLibraryScan;
import net.micode.notes.ai.AgentLibrarySource;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.model.RecycleBin;
import net.micode.notes.model.WorkingNote;

import java.util.HashSet;

/** Isolated provider coverage for whole-library scope. Never calls an AI service. */
public class AgentLibraryTest extends NoteFeatureTestCase {
    public void testAllFoldersIncludedAndDeletedNotesExcluded() throws Exception {
        WorkingNote root = saved("root note", 0);
        long first = folder("first folder", 0), nested = folder("nested folder", first);
        WorkingNote child = saved("nested note", nested);
        WorkingNote recycled = saved("recycled note", 0);
        assertTrue(RecycleBin.trash(resolver, ids(recycled.getNoteId())).success);
        WorkingNote tombstone = saved("sync tombstone", 0);
        ContentValues moved = new ContentValues();
        moved.put(NoteColumns.PARENT_ID, Notes.ID_TRASH_FOLER);
        resolver.update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, tombstone.getNoteId()), moved, null, null);

        HashSet<Long> found = new HashSet<>();
        try (AgentLibrarySource source = new AgentLibrarySource(resolver)) {
            assertEquals(2, source.total());
            AgentLibraryScan.Note note;
            while ((note = source.next()) != null) found.add(note.id);
        }
        assertEquals(ids(root.getNoteId(), child.getNoteId()), found);
        assertEquals("root note", text(root.getNoteId(), NoteColumns.SNIPPET));
        assertEquals("nested note", text(child.getNoteId(), NoteColumns.SNIPPET));
        assertEquals(1, RecycleBin.count(resolver));
    }

    public void testSourceDoesNotTruncateLongBodyAndKeepsDatesAndExplicitTitle() throws Exception {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 7000; i++) body.append('字');
        body.append("最后一项任务");
        WorkingNote saved = saved(body.toString(), 0);
        ContentValues title = new ContentValues();
        title.put(NoteColumns.TITLE, "完整正文测试");
        resolver.update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, saved.getNoteId()), title, null, null);
        date(saved.getNoteId(), 1796778000000L, 1796691600000L);
        try (AgentLibrarySource source = new AgentLibrarySource(resolver)) {
            AgentLibraryScan.Note note = source.next();
            assertEquals(body.toString(), note.body);
            assertEquals("完整正文测试", note.title);
            assertNotNull(note.created);
            assertNotNull(note.modified);
            assertFalse(note.created.equals(note.modified));
            assertNull(source.next());
        }
    }
}
