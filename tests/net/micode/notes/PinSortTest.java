package net.micode.notes;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Instrumentation;
import android.content.ContentUris;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.view.View;
import android.widget.EditText;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.NotesDatabaseHelper;
import net.micode.notes.data.NotesProvider;
import net.micode.notes.model.NoteEditSession;
import net.micode.notes.model.NoteOrdering;
import net.micode.notes.model.NoteTags;
import net.micode.notes.model.RecycleBin;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.ui.NoteEditActivity;
import net.micode.notes.ui.NotesListActivity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Unified list management, transactional pinning, sorting and migration invariants. */
public class PinSortTest extends NoteFeatureTestCase {
    public void testPinNoteAndFolderPreservesContentAndEditDates() {
        WorkingNote note = saved("original body", 0);
        note.setTitle("title"); note.setTags(NoteTags.STUDY); assertTrue(note.saveNote());
        long folder = folder("folder", 0);
        long modified = number(note.getNoteId(), NoteColumns.MODIFIED_DATE);
        long folderModified = number(folder, NoteColumns.MODIFIED_DATE);
        assertTrue(NoteOrdering.setPinned(resolver, note.getNoteId(), false, true));
        assertTrue(NoteOrdering.setPinned(resolver, folder, false, true));
        assertEquals(1, number(note.getNoteId(), NoteColumns.PINNED));
        assertEquals(1, number(folder, NoteColumns.PINNED));
        assertEquals(modified, number(note.getNoteId(), NoteColumns.MODIFIED_DATE));
        assertEquals(folderModified, number(folder, NoteColumns.MODIFIED_DATE));
        WorkingNote loaded = WorkingNote.load(context, note.getNoteId());
        assertEquals("original body", loaded.getContent()); assertEquals("title", loaded.getTitle());
        assertEquals(NoteTags.STUDY, loaded.getTags());
        assertTrue(NoteOrdering.setPinned(resolver, note.getNoteId(), true, false));
        assertEquals(0, number(note.getNoteId(), NoteColumns.PINNED));
    }

    public void testInvalidStaleAndRecycledPinTargetsAreRejected() {
        WorkingNote note = saved("note", 0);
        assertFalse(NoteOrdering.setPinned(resolver, 0, false, true));
        assertFalse(NoteOrdering.setPinned(resolver, Notes.ID_CALL_RECORD_FOLDER, false, true));
        assertFalse(NoteOrdering.setPinned(resolver, 998877L, false, true));
        assertTrue(NoteOrdering.setPinned(resolver, note.getNoteId(), false, true));
        assertFalse(NoteOrdering.setPinned(resolver, note.getNoteId(), false, true));
        assertTrue(RecycleBin.trash(resolver, ids(note.getNoteId())).success);
        assertFalse(NoteOrdering.setPinned(resolver, note.getNoteId(), true, false));
        assertEquals(1, number(note.getNoteId(), NoteColumns.PINNED));
    }

    public void testDateSortPartitionsPinsAndFoldersBeforeOrdinaryNotes() {
        long f = folder("ordinary folder", 0);
        WorkingNote a = saved("a", 0), b = saved("b", 0), pin = saved("pin", 0);
        // Creation dates deliberately disagree with the requested modification-time order.
        date(a.getNoteId(), 100, 10); date(b.getNoteId(), 200, 20); date(pin.getNoteId(), 1, 1);
        assertTrue(NoteOrdering.setPinned(resolver, pin.getNoteId(), false, true));
        assertEquals(Arrays.asList(pin.getNoteId(), f, b.getNoteId(), a.getNoteId()), ordered(NoteOrdering.MODIFIED));
        assertEquals(Arrays.asList(pin.getNoteId(), f, a.getNoteId(), b.getNoteId()), ordered(NoteOrdering.MODIFIED_ASC));
        assertTrue(NoteOrdering.setPinned(resolver, f, false, true));
        assertEquals(Arrays.asList(f, pin.getNoteId(), b.getNoteId(), a.getNoteId()), ordered(NoteOrdering.MODIFIED));
        assertEquals(Arrays.asList(f, pin.getNoteId(), a.getNoteId(), b.getNoteId()), ordered(NoteOrdering.MODIFIED_ASC));
        date(a.getNoteId(), 200, 10);
        assertEquals(Arrays.asList(f, pin.getNoteId(), b.getNoteId(), a.getNoteId()), ordered(NoteOrdering.MODIFIED_ASC));
    }

    public void testTitleSortUsesExactDisplayedFallbackAndStableTies() {
        WorkingNote a = saved("ignored body", 0); a.setTitle("Alpha"); assertTrue(a.saveNote());
        WorkingNote b = saved("\n□ Beta。后面的句子不参与标题排序。", 0);
        WorkingNote c = saved("ignored", 0); c.setTitle("Beta。A"); assertTrue(c.saveNote());
        assertEquals(Arrays.asList(a.getNoteId(), b.getNoteId(), c.getNoteId()), ordered(NoteOrdering.TITLE_ASC));
        assertEquals(Arrays.asList(c.getNoteId(), b.getNoteId(), a.getNoteId()), ordered(NoteOrdering.TITLE_DESC));
        WorkingNote duplicate = saved("ignored", 0); duplicate.setTitle("Alpha"); assertTrue(duplicate.saveNote());
        assertEquals(Arrays.asList(duplicate.getNoteId(), a.getNoteId(), b.getNoteId(), c.getNoteId()), ordered(NoteOrdering.TITLE_ASC));
    }

    public void testPinnedFolderAndChildSurviveRecycleAndRestore() {
        long f = folder("folder", 0); WorkingNote child = saved("child", f);
        assertTrue(NoteOrdering.setPinned(resolver, f, false, true));
        assertTrue(NoteOrdering.setPinned(resolver, child.getNoteId(), false, true));
        assertTrue(RecycleBin.trash(resolver, ids(f)).success);
        assertTrue(RecycleBin.restore(resolver, ids(f)).success);
        assertEquals(1, number(f, NoteColumns.PINNED));
        assertEquals(1, number(child.getNoteId(), NoteColumns.PINNED));
        assertEquals(f, number(child.getNoteId(), NoteColumns.PARENT_ID));
    }

    public void testDiscardingTextEditDoesNotUndoIndependentPinChange() {
        WorkingNote note = saved("saved text", 0);
        NoteEditSession checkpoint = note.beginEditSession();
        note.setWorkingText("autosaved edit"); assertTrue(note.saveNote());
        assertTrue(NoteOrdering.setPinned(resolver, note.getNoteId(), false, true));
        assertTrue(note.discardChanges(checkpoint));
        assertEquals("saved text", WorkingNote.load(context, note.getNoteId()).getContent());
        assertEquals(1, number(note.getNoteId(), NoteColumns.PINNED));
    }

    public void testSyncedPermanentDeletionClearsPinPreference() {
        WorkingNote note = saved("sync content", 0);
        ContentValues values = new ContentValues(); values.put(NoteColumns.GTASK_ID, "remote-fixture");
        resolver.update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, note.getNoteId()), values, null, null);
        assertTrue(NoteOrdering.setPinned(resolver, note.getNoteId(), false, true));
        assertTrue(RecycleBin.trash(resolver, ids(note.getNoteId())).success);
        assertTrue(RecycleBin.purge(resolver, ids(note.getNoteId())).success);
        assertEquals(0, number(note.getNoteId(), NoteColumns.PINNED));
        assertEquals(Notes.ID_TRASH_FOLER, number(note.getNoteId(), NoteColumns.PARENT_ID));
    }

    public void testRenameFolderChecksNamesAndPreservesIdentityAndChildren() {
        long f = folder("old", 0); WorkingNote child = saved("child", f); folder("duplicate", 0);
        assertTrue(NoteOrdering.setPinned(resolver, f, false, true));
        assertTrue(NoteOrdering.renameFolder(resolver, f, "old", "old"));
        assertTrue(NoteOrdering.renameFolder(resolver, f, "old", "  renamed  "));
        assertEquals("renamed", text(f, NoteColumns.SNIPPET));
        assertEquals(f, number(child.getNoteId(), NoteColumns.PARENT_ID));
        assertEquals(1, number(f, NoteColumns.NOTES_COUNT));
        assertEquals(1, number(f, NoteColumns.PINNED));
        assertFalse(NoteOrdering.renameFolder(resolver, f, "renamed", "duplicate"));
        assertFalse(NoteOrdering.renameFolder(resolver, f, "renamed", "   "));
        assertFalse(NoteOrdering.renameFolder(resolver, f, "stale name", "changed"));
        assertFalse(NoteOrdering.renameFolder(resolver, child.getNoteId(), "child", "new"));
        assertEquals("renamed", text(f, NoteColumns.SNIPPET));
        assertTrue(RecycleBin.trash(resolver, ids(f)).success);
        assertFalse(NoteOrdering.renameFolder(resolver, f, "renamed", "changed"));
    }

    public void testMutationFailuresPreserveStateAndCanRetry() {
        WorkingNote note = saved("note", 0); long f = folder("old", 0);
        provider.failBefore = true;
        assertFalse(NoteOrdering.setPinned(resolver, note.getNoteId(), false, true));
        assertEquals(0, number(note.getNoteId(), NoteColumns.PINNED));
        provider.failBefore = false; provider.failAfter = true;
        assertFalse(NoteOrdering.renameFolder(resolver, f, "old", "new"));
        assertEquals("old", text(f, NoteColumns.SNIPPET));
        provider.failAfter = false;
        assertTrue(NoteOrdering.renameFolder(resolver, f, "old", "new"));
        assertTrue(NoteOrdering.setPinned(resolver, note.getNoteId(), false, true));
    }

    public void testV7UpgradeAddsDefaultPinWithoutChangingSavedData() {
        WorkingNote note = saved("old body", 0); note.setTitle("old title");
        note.setTags(NoteTags.STUDY); assertTrue(note.saveNote());
        SQLiteDatabase db = helper.getWritableDatabase();
        String schema;
        try (Cursor c = db.rawQuery("SELECT sql FROM sqlite_master WHERE name='note'", null)) {
            assertTrue(c.moveToFirst()); schema = c.getString(0);
        }
        ArrayList<String> triggers = new ArrayList<String>();
        try (Cursor c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='trigger'", null)) {
            while (c.moveToNext()) { triggers.add(c.getString(0)); }
        }
        for (String trigger : triggers) { db.execSQL("DROP TRIGGER " + trigger); }
        db.execSQL("ALTER TABLE note RENAME TO pin_upgrade_fixture");
        db.execSQL(schema.replace(",pinned INTEGER NOT NULL DEFAULT 0", ""));
        ArrayList<String> columns = new ArrayList<String>();
        try (Cursor c = db.rawQuery("PRAGMA table_info(note)", null)) {
            while (c.moveToNext()) { columns.add(c.getString(1)); }
        }
        String names = android.text.TextUtils.join(",", columns);
        db.execSQL("INSERT INTO note(" + names + ") SELECT " + names + " FROM pin_upgrade_fixture");
        db.execSQL("DROP TABLE pin_upgrade_fixture");
        db.setVersion(7); helper.close(); helper = new NotesDatabaseHelper(context);
        set(provider, NotesProvider.class, "mHelper", helper);
        assertEquals(9, helper.getWritableDatabase().getVersion());
        WorkingNote loaded = WorkingNote.load(context, note.getNoteId());
        assertEquals("old body", loaded.getContent()); assertEquals("old title", loaded.getTitle());
        assertEquals(NoteTags.STUDY, loaded.getTags());
        assertEquals(0, number(note.getNoteId(), NoteColumns.PINNED));
    }

    public void testBatchPinRollsBackWhenAnySelectedStateIsStale() {
        WorkingNote first = saved("first", 0), stale = saved("stale", 0);
        Map<Long, Boolean> expected = new LinkedHashMap<Long, Boolean>();
        expected.put(first.getNoteId(), false); expected.put(stale.getNoteId(), false);
        assertTrue(NoteOrdering.setPinned(resolver, stale.getNoteId(), false, true));
        assertFalse(NoteOrdering.setPinned(resolver, expected, true));
        assertEquals(0, number(first.getNoteId(), NoteColumns.PINNED));
        assertEquals(1, number(stale.getNoteId(), NoteColumns.PINNED));
        assertEquals("first", WorkingNote.load(context, first.getNoteId()).getContent());
    }

    public void testMixedNoteAndFolderBatchPinPreservesDatesAndCanUnpin() {
        WorkingNote note = saved("keep body", 0); long f = folder("keep folder", 0);
        long noteDate = number(note.getNoteId(), NoteColumns.MODIFIED_DATE);
        long folderDate = number(f, NoteColumns.MODIFIED_DATE);
        Map<Long, Boolean> expected = new LinkedHashMap<Long, Boolean>();
        expected.put(note.getNoteId(), false); expected.put(f, false);
        assertTrue(NoteOrdering.setPinned(resolver, expected, true));
        expected.put(note.getNoteId(), true); expected.put(f, true);
        assertTrue(NoteOrdering.setPinned(resolver, expected, false));
        assertEquals(0, number(note.getNoteId(), NoteColumns.PINNED));
        assertEquals(0, number(f, NoteColumns.PINNED));
        assertEquals(noteDate, number(note.getNoteId(), NoteColumns.MODIFIED_DATE));
        assertEquals(folderDate, number(f, NoteColumns.MODIFIED_DATE));
    }

    public void testBatchPinRejectsRecycledMembersWithoutPartialChanges() {
        WorkingNote note = saved("active", 0); long f = folder("recycled", 0);
        assertTrue(RecycleBin.trash(resolver, ids(f)).success);
        Map<Long, Boolean> expected = new LinkedHashMap<Long, Boolean>();
        expected.put(note.getNoteId(), false); expected.put(f, false);
        assertFalse(NoteOrdering.setPinned(resolver, expected, true));
        assertEquals(0, number(note.getNoteId(), NoteColumns.PINNED));
        assertFalse(NoteOrdering.setPinned(resolver, new LinkedHashMap<Long, Boolean>(), true));
    }

    public void testClickFolderOpensFolderWithoutEnteringManagement() throws Exception {
        long f = folder("folder", 0); saved("child", f);
        openHome(); waitRows(f); tap(f); waitFolder(f);
        assertEquals(0, number(f, NoteColumns.PINNED));
        onMain(() -> assertFalse(adapter().isInChoiceMode()));
    }

    public void testClickNoteOpensEditorWithoutPinning() throws Exception {
        WorkingNote note = saved("open by tap", 0);
        openHome(); waitRows(note.getNoteId());
        Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(NoteEditActivity.class.getName(), null, false);
        try {
            tap(note.getNoteId());
            editor = (NoteEditActivity) getInstrumentation().waitForMonitorWithTimeout(monitor, 5000);
            assertNotNull(editor);
            assertEquals(note.getNoteId(), ((WorkingNote) get(editor, NoteEditActivity.class, "mWorkingNote")).getNoteId());
            assertEquals(0, number(note.getNoteId(), NoteColumns.PINNED));
        } finally { getInstrumentation().removeMonitor(monitor); }
    }

    public void testLongPressNoteOffersPinAndUnpinWithoutNavigation() throws Exception {
        WorkingNote note = saved("long press note", 0);
        openHome(); waitRows(note.getNoteId()); longPress(note.getNoteId());
        onMain(() -> {
            assertTrue(adapter().isInChoiceMode());
            assertEquals(View.VISIBLE, home.findViewById(R.id.selection_actions).getVisibility());
            assertEquals(View.GONE, home.findViewById(R.id.selection_rename).getVisibility());
            assertEquals(0L, get(home, NotesListActivity.class, "mCurrentFolderId"));
            home.findViewById(R.id.selection_pin).performClick();
        });
        waitPinned(note.getNoteId(), true);
        longPress(note.getNoteId());
        onMain(() -> {
            assertEquals(home.getString(R.string.menu_unpin_note),
                    ((android.widget.Button) home.findViewById(R.id.selection_pin)).getText().toString());
            home.findViewById(R.id.selection_pin).performClick();
        });
        waitPinned(note.getNoteId(), false);
    }

    public void testLongPressFolderSelectsAndAllowsRename() throws Exception {
        long f = folder("original", 0); WorkingNote child = saved("child", f);
        openHome(); waitRows(f); longPress(f);
        onMain(() -> {
            assertTrue(adapter().isInChoiceMode());
            assertEquals(0L, get(home, NotesListActivity.class, "mCurrentFolderId"));
            assertEquals(View.VISIBLE, home.findViewById(R.id.selection_rename).getVisibility());
            assertEquals(View.VISIBLE, row(f).findViewById(android.R.id.checkbox).getVisibility());
            home.findViewById(R.id.selection_rename).performClick();
            AlertDialog dialog = (AlertDialog) get(home, NotesListActivity.class, "mFolderDialog");
            ((EditText) dialog.findViewById(R.id.et_foler_name)).setText("  renamed  ");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        waitName(f, "renamed");
        assertEquals(f, number(child.getNoteId(), NoteColumns.PARENT_ID));
        onMain(() -> assertFalse(adapter().isInChoiceMode()));
    }

    public void testMixedSelectionHidesRenameAndPinsAllMembers() throws Exception {
        long f = folder("mixed", 0); WorkingNote note = saved("mixed note", 0);
        assertTrue(NoteOrdering.setPinned(resolver, f, false, true));
        openHome(); waitRows(f, note.getNoteId()); longPress(f); tap(note.getNoteId());
        onMain(() -> {
            assertEquals(2, adapter().getSelectedCount());
            assertEquals(View.GONE, home.findViewById(R.id.selection_rename).getVisibility());
            assertEquals(View.GONE, home.findViewById(R.id.selection_move).getVisibility());
            assertEquals(home.getString(R.string.menu_pin_note),
                    ((android.widget.Button) home.findViewById(R.id.selection_pin)).getText().toString());
            home.findViewById(R.id.selection_pin).performClick();
        });
        waitPinned(note.getNoteId(), true);
        assertEquals(1, number(f, NoteColumns.PINNED));
        onMain(() -> assertFalse(adapter().isInChoiceMode()));
    }

    public void testSelectAllIncludesFoldersAndEmptySelectionDisablesActions() throws Exception {
        long f = folder("all", 0); WorkingNote note = saved("note", 0);
        openHome(); waitRows(f, note.getNoteId()); longPress(f);
        onMain(() -> {
            home.findViewById(R.id.selection_all).performClick();
            assertEquals(ids(f, note.getNoteId()), adapter().getSelectedItemIds());
            assertTrue(adapter().isAllSelected());
            home.findViewById(R.id.selection_all).performClick();
            assertEquals(0, adapter().getSelectedCount());
            assertFalse(home.findViewById(R.id.selection_pin).isEnabled());
            assertFalse(home.findViewById(R.id.selection_delete).isEnabled());
            assertEquals(View.GONE, home.findViewById(R.id.selection_rename).getVisibility());
            home.findViewById(R.id.selection_cancel).performClick();
            assertFalse(adapter().isInChoiceMode());
            assertEquals(View.VISIBLE, home.findViewById(R.id.more_options).getVisibility());
        });
    }

    public void testTapWhileSelectingTogglesWithoutOpeningFolder() throws Exception {
        long f = folder("stay home", 0); WorkingNote note = saved("stay too", 0);
        openHome(); waitRows(f, note.getNoteId()); longPress(note.getNoteId()); tap(f);
        onMain(() -> {
            assertEquals(ids(f, note.getNoteId()), adapter().getSelectedItemIds());
            assertEquals(0L, get(home, NotesListActivity.class, "mCurrentFolderId"));
        });
        tap(f);
        onMain(() -> assertEquals(ids(note.getNoteId()), adapter().getSelectedItemIds()));
    }

    public void testBackExitsManagementBeforeLeavingFolder() throws Exception {
        long f = folder("back", 0); WorkingNote note = saved("inside", f);
        openHome(); waitRows(f); tap(f); waitFolder(f); waitRows(note.getNoteId());
        longPress(note.getNoteId());
        onMain(() -> {
            home.onBackPressed();
            assertFalse(adapter().isInChoiceMode());
            assertEquals(f, get(home, NotesListActivity.class, "mCurrentFolderId"));
            assertEquals(View.VISIBLE, home.findViewById(R.id.btn_new_note).getVisibility());
            home.onBackPressed();
            assertEquals(0L, get(home, NotesListActivity.class, "mCurrentFolderId"));
        });
    }

    public void testSortSelectionPersistsAndAppliesAfterRecreation() throws Exception {
        WorkingNote a = saved("Alpha", 0), b = saved("Beta", 0);
        openHome(); waitRows(b.getNoteId(), a.getNoteId());
        chooseSort(NoteOrdering.TITLE_DESC); waitRows(b.getNoteId(), a.getNoteId());
        assertEquals(NoteOrdering.TITLE_DESC, NoteOrdering.load(target));
        Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(NotesListActivity.class.getName(), null, false);
        try {
            onMain(() -> home.recreate());
            Activity recreated = getInstrumentation().waitForMonitorWithTimeout(monitor, 5000);
            assertNotNull(recreated); home = (NotesListActivity) recreated;
            waitRows(b.getNoteId(), a.getNoteId());
            chooseSort(NoteOrdering.TITLE_ASC); waitRows(a.getNoteId(), b.getNoteId());
        } finally { getInstrumentation().removeMonitor(monitor); }
    }

    public void testTagFilterAndFolderListRespectPinAndSort() throws Exception {
        long f = folder("folder", 0);
        WorkingNote a = saved("Alpha", 0), b = saved("Beta", f); saved("not tagged", f);
        a.setTags(NoteTags.STUDY); b.setTags(NoteTags.STUDY); assertTrue(a.saveNote()); assertTrue(b.saveNote());
        assertTrue(NoteOrdering.setPinned(resolver, a.getNoteId(), false, true));
        openHome(); waitRows(a.getNoteId(), f);
        onMain(() -> invoke(home, "applyTagFilter", new Class<?>[] {int.class}, NoteTags.STUDY));
        waitRows(a.getNoteId(), b.getNoteId());
        chooseSort(NoteOrdering.TITLE_DESC); waitRows(a.getNoteId(), b.getNoteId());
    }

    public void testExternalReorderPreservesSelectedId() throws Exception {
        WorkingNote a = saved("a", 0), b = saved("b", 0);
        date(a.getNoteId(), 1000, 1000); date(b.getNoteId(), 2000, 2000);
        openHome(); waitRows(b.getNoteId(), a.getNoteId()); longPress(b.getNoteId());
        assertTrue(NoteOrdering.setPinned(resolver, a.getNoteId(), false, true));
        target.getContentResolver().notifyChange(Notes.CONTENT_NOTE_URI, null);
        waitRows(a.getNoteId(), b.getNoteId());
        onMain(() -> {
            assertTrue(adapter().isInChoiceMode());
            assertEquals(ids(b.getNoteId()), adapter().getSelectedItemIds());
        });
    }

    public void testInsideFolderRespectsTitleSortAndPinChanges() throws Exception {
        long f = folder("folder", 0); WorkingNote a = saved("Alpha", f), b = saved("Beta", f);
        assertTrue(NoteOrdering.setPinned(resolver, b.getNoteId(), false, true));
        openHome(); waitRows(f); tap(f); waitFolder(f);
        chooseSort(NoteOrdering.TITLE_ASC); waitRows(b.getNoteId(), a.getNoteId());
        longPress(b.getNoteId()); onMain(() -> home.findViewById(R.id.selection_pin).performClick());
        waitRows(a.getNoteId(), b.getNoteId());
    }

    public void testFolderDeletionRequiresConfirmationAndIsRecoverable() throws Exception {
        long f = folder("delete folder", 0); WorkingNote child = saved("keep child body", f);
        openHome(); waitRows(f); longPress(f);
        onMain(() -> {
            home.findViewById(R.id.selection_delete).performClick();
            ((AlertDialog) get(home, NotesListActivity.class, "mFolderDialog"))
                    .getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        });
        assertEquals(0, RecycleBin.count(resolver));
        onMain(() -> {
            home.findViewById(R.id.selection_delete).performClick();
            ((AlertDialog) get(home, NotesListActivity.class, "mFolderDialog"))
                    .getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        waitFor(() -> adapter().getCount() == 0 && !(Boolean) get(home, NotesListActivity.class, "mRecycleBusy"));
        assertEquals(2, RecycleBin.count(resolver));
        assertTrue(RecycleBin.restore(resolver, ids(f)).success);
        assertEquals("keep child body", WorkingNote.load(context, child.getNoteId()).getContent());
        assertEquals(f, number(child.getNoteId(), NoteColumns.PARENT_ID));
    }
}
