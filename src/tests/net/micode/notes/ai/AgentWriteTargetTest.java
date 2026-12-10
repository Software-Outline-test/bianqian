package net.micode.notes.ai;

import android.content.ContentUris;
import android.content.ContentValues;
import net.micode.notes.NoteFeatureTestCase;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.model.RecycleBin;
import java.util.Collections;

/** Isolated native target selection; no model requests or UI automation. */
public class AgentWriteTargetTest extends NoteFeatureTestCase {
    private long named(String title, String body, long folder) {
        long id = saved(body, folder).getNoteId();
        ContentValues values = new ContentValues(); values.put(NoteColumns.TITLE, title);
        resolver.update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id), values, null, null);
        return id;
    }

    public void testExactTitlesExcludePartialMatchesAndRecycledNotes() throws Exception {
        long target = named("课程 笔记", "目标正文", folder("学习", 0));
        named("课程 笔记归档", "部分同名", 0);
        long deleted = named("课程 笔记", "回收站正文", 0);
        assertTrue(RecycleBin.trash(resolver, ids(deleted)).success);
        AgentWriteTarget candidates = new AgentWriteTarget(resolver, "课程 笔记");
        assertEquals(1, candidates.items.size());
        assertEquals(target, candidates.items.get(0).id);
        assertEquals("学习", candidates.items.get(0).folder);
        assertEquals("目标正文", candidates.items.get(0).preview);
    }

    public void testPagesOnlyAcceptVisibleChoicesAndRejectStalePages() throws Exception {
        long[] ids = new long[5];
        for (int i = 0; i < ids.length; i++) ids[i] = named("同名", "正文" + i, 0);
        AgentWriteTarget candidates = new AgentWriteTarget(resolver, "同名");
        AgentQuestion first = candidates.question(target);
        assertTrue(first.options.size() <= 5);
        assertNull(candidates.choose(first, Collections.singleton("next"), ""));
        AgentQuestion second = candidates.question(target);
        assertTrue(second.options.size() <= 5);
        try {
            candidates.choose(first, Collections.singleton("next"), ""); fail("Stale page");
        } catch (IllegalArgumentException expected) { }
        try {
            candidates.choose(second, Collections.singleton("note_" + ids[0]), ""); fail("Invisible note");
        } catch (IllegalArgumentException expected) { }
        assertEquals(ids[2], candidates.choose(second, Collections.singleton("note_" + ids[2]), "").id);
    }
}
