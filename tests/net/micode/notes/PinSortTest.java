package net.micode.notes;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Instrumentation;
import android.content.ContentUris;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.EditText;
import android.widget.PopupMenu;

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

/** Mouse gestures, pinning, sorting, folder operations and migration invariants. */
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
        date(a.getNoteId(), 100, 20); date(b.getNoteId(), 200, 10); date(pin.getNoteId(), 1, 1);
        assertTrue(NoteOrdering.setPinned(resolver, pin.getNoteId(), false, true));
        assertEquals(Arrays.asList(pin.getNoteId(), f, b.getNoteId(), a.getNoteId()), ordered(NoteOrdering.MODIFIED));
        assertEquals(Arrays.asList(pin.getNoteId(), f, a.getNoteId(), b.getNoteId()), ordered(NoteOrdering.CREATED));
        assertTrue(NoteOrdering.setPinned(resolver, f, false, true));
        assertEquals(Arrays.asList(f, pin.getNoteId(), b.getNoteId(), a.getNoteId()), ordered(NoteOrdering.MODIFIED));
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

    public void testPrimaryFolderClickOpensFolderWithoutPinning() throws Exception {
        long f = folder("folder", 0); saved("child", f);
        openHome(); waitRows(f);
        mouse(f, false);
        waitFolder(f);
        assertEquals(0, number(f, NoteColumns.PINNED));
        onMain(() -> assertNull(popup()));
    }

    public void testRealAndroidWindowMouseDispatchOpensSecondaryMenu() throws Exception {
        long f = folder("window mouse dispatch", 0);
        openHome(); waitRows(f);
        SystemClock.sleep(300);
        int[] point = new int[2];
        onMain(() -> {
            View child = row(f);
            child.getLocationOnScreen(point);
            point[0] += child.getWidth() / 2;
            point[1] += child.getHeight() / 2;
        });
        MotionEvent.PointerProperties p = new MotionEvent.PointerProperties();
        p.id = 0; p.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords c = new MotionEvent.PointerCoords();
        c.x = point[0]; c.y = point[1]; c.pressure = 1; c.size = 1;
        long downTime = SystemClock.uptimeMillis();
        for (int action : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1,
                    new MotionEvent.PointerProperties[] {p}, new MotionEvent.PointerCoords[] {c}, 0,
                    action == MotionEvent.ACTION_DOWN ? MotionEvent.BUTTON_SECONDARY : 0,
                    1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
            try { assertTrue(getInstrumentation().getUiAutomation().injectInputEvent(event, true)); }
            finally { event.recycle(); }
        }
        waitFor(() -> popup() != null);
        onMain(() -> {
            assertEquals(0L, get(home, NotesListActivity.class, "mCurrentFolderId"));
            assertNotNull(popup().getMenu().findItem(R.id.menu_pin_note));
            assertNotNull(popup().getMenu().findItem(R.id.menu_rename_folder));
        });
    }

    public void testPrimaryNoteClickOpensEditorWithoutPinning() throws Exception {
        WorkingNote note = saved("open by primary", 0);
        openHome(); waitRows(note.getNoteId());
        Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(NoteEditActivity.class.getName(), null, false);
        try {
            mouse(note.getNoteId(), false);
            editor = (NoteEditActivity) getInstrumentation().waitForMonitorWithTimeout(monitor, 5000);
            assertNotNull(editor);
            assertEquals(note.getNoteId(), ((WorkingNote) get(editor, NoteEditActivity.class, "mWorkingNote")).getNoteId());
            assertEquals(0, number(note.getNoteId(), NoteColumns.PINNED));
        } finally { getInstrumentation().removeMonitor(monitor); }
    }

    public void testSecondaryNoteClickOffersPinAndUnpinWithoutOpeningEditor() throws Exception {
        WorkingNote note = saved("右键便签", 0);
        openHome(); waitRows(note.getNoteId());
        onMain(() -> {
            home.onItemLongClick(list(), row(note.getNoteId()), 0, note.getNoteId());
            assertTrue(adapter().isInChoiceMode());
        });
        mouse(note.getNoteId(), true);
        onMain(() -> {
            assertNotNull(popup());
            assertEquals(1, popup().getMenu().size());
            assertEquals(home.getString(R.string.menu_pin_note), popup().getMenu().findItem(R.id.menu_pin_note).getTitle());
            assertFalse(adapter().isInChoiceMode());
        });
        capture("pin-note-context.png");
        onMain(() -> popup().getMenu().performIdentifierAction(R.id.menu_pin_note, 0));
        waitPinned(note.getNoteId(), true);
        capture("pin-note-list.png");
        mouse(note.getNoteId(), true);
        onMain(() -> {
            assertEquals(home.getString(R.string.menu_unpin_note), popup().getMenu().findItem(R.id.menu_pin_note).getTitle());
            popup().getMenu().performIdentifierAction(R.id.menu_pin_note, 0);
        });
        waitPinned(note.getNoteId(), false);
        onMain(() -> assertEquals(View.GONE, row(note.getNoteId()).findViewById(R.id.iv_pinned).getVisibility()));
    }

    public void testSecondaryFolderOffersPinAndRenameWithoutOpeningFolder() throws Exception {
        long f = folder("原文件夹", 0); WorkingNote child = saved("child", f);
        openHome(); waitRows(f);
        mouse(f, true);
        onMain(() -> {
            assertEquals(3, popup().getMenu().size());
            assertNotNull(popup().getMenu().findItem(R.id.menu_rename_folder));
            assertEquals(0L, get(home, NotesListActivity.class, "mCurrentFolderId"));
        });
        capture("pin-folder-context.png");
        onMain(() -> popup().getMenu().performIdentifierAction(R.id.menu_rename_folder, 0));
        onMain(() -> {
            AlertDialog dialog = (AlertDialog) get(home, NotesListActivity.class, "mFolderDialog");
            ((EditText) dialog.findViewById(R.id.et_foler_name)).setText("  重命名文件夹  ");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        waitName(f, "重命名文件夹");
        mouse(f, true);
        onMain(() -> popup().getMenu().performIdentifierAction(R.id.menu_pin_note, 0));
        waitPinned(f, true);
        assertEquals(f, number(child.getNoteId(), NoteColumns.PARENT_ID));
    }

    public void testMixedSecondaryEventsShowOnlyOneMenuAndCancelDoesNotClick() throws Exception {
        long f = folder("mouse sequence", 0);
        openHome(); waitRows(f);
        onMain(() -> {
            View child = row(f); float x = child.getWidth() / 2f, y = child.getTop() + child.getHeight() / 2f;
            dispatch(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_SECONDARY, x, y, false);
            dispatch(MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.BUTTON_SECONDARY, x, y, true);
            dispatch(MotionEvent.ACTION_BUTTON_RELEASE, 0, x, y, true);
            PopupMenu first = popup(); assertNotNull(first);
            dispatch(MotionEvent.ACTION_UP, 0, x, y, false);
            assertSame(first, popup());
            first.dismiss();
            dispatch(MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.BUTTON_SECONDARY, x, y, true);
            dispatch(MotionEvent.ACTION_BUTTON_RELEASE, 0, x, y, true);
            assertNotNull(popup());
            popup().dismiss();
            dispatch(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_SECONDARY, x, y, false);
            dispatch(MotionEvent.ACTION_CANCEL, 0, x, y, false);
            assertNull(popup());
        });
        mouse(f, false); waitFolder(f);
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
            onMain(() -> assertEquals(NoteOrdering.TITLE_DESC, get(home, NotesListActivity.class, "mSortMode")));
            chooseSort(NoteOrdering.TITLE_ASC); waitRows(a.getNoteId(), b.getNoteId());
            capture("pin-sort-title.png");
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

    public void testExternalReorderClearsPositionalSelection() throws Exception {
        WorkingNote a = saved("a", 0), b = saved("b", 0);
        date(a.getNoteId(), 100, 10); date(b.getNoteId(), 200, 20);
        openHome(); waitRows(b.getNoteId(), a.getNoteId());
        onMain(() -> home.onItemLongClick(list(), row(b.getNoteId()), 0, b.getNoteId()));
        onMain(() -> assertTrue(adapter().isInChoiceMode()));
        ContentValues values = new ContentValues(); values.put(NoteColumns.MODIFIED_DATE, 300);
        target.getContentResolver().update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, a.getNoteId()), values, null, null);
        waitRows(a.getNoteId(), b.getNoteId());
        onMain(() -> {
            assertFalse(adapter().isInChoiceMode());
            assertEquals(View.VISIBLE, home.findViewById(R.id.more_options).getVisibility());
        });
    }

    public void testInsideFolderRespectsTitleSortAndPinChanges() throws Exception {
        long f = folder("folder", 0);
        WorkingNote a = saved("Alpha", f), b = saved("Beta", f);
        assertTrue(NoteOrdering.setPinned(resolver, b.getNoteId(), false, true));
        openHome(); waitRows(f); mouse(f, false); waitFolder(f);
        waitRows(b.getNoteId(), a.getNoteId());
        chooseSort(NoteOrdering.TITLE_ASC); waitRows(b.getNoteId(), a.getNoteId());
        mouse(b.getNoteId(), true);
        onMain(() -> popup().getMenu().performIdentifierAction(R.id.menu_pin_note, 0));
        waitRows(a.getNoteId(), b.getNoteId());
    }

    public void testFolderLongPressDoesNotOpenActionsOrNavigate() throws Exception {
        long f = folder("long press must not show folder actions", 0);
        openHome(); waitRows(f);
        int[] point = new int[2];
        onMain(() -> {
            View child = row(f); child.getLocationOnScreen(point);
            point[0] += child.getWidth() / 2; point[1] += child.getHeight() / 2;
        });
        MotionEvent.PointerProperties p = new MotionEvent.PointerProperties();
        p.id = 0; p.toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords c = new MotionEvent.PointerCoords();
        c.x = point[0]; c.y = point[1]; c.pressure = 1; c.size = 1;
        long downTime = SystemClock.uptimeMillis();
        for (int action : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1,
                    new MotionEvent.PointerProperties[] {p}, new MotionEvent.PointerCoords[] {c},
                    0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
            try { assertTrue(getInstrumentation().getUiAutomation().injectInputEvent(event, true)); }
            finally { event.recycle(); }
            if (action == MotionEvent.ACTION_DOWN) { SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 200); }
        }
        SystemClock.sleep(200);
        onMain(() -> {
            assertNull(popup());
            assertFalse(list().showContextMenu());
            assertEquals(0L, get(home, NotesListActivity.class, "mCurrentFolderId"));
            assertFalse(adapter().isInChoiceMode());
        });
        mouse(f, true);
        onMain(() -> {
            assertNotNull(popup());
            assertNotNull(popup().getMenu().findItem(R.id.menu_pin_note));
            assertNotNull(popup().getMenu().findItem(R.id.menu_rename_folder));
        });
    }

    public void testSecondaryFolderDeletionRequiresConfirmationAndIsRecoverable() throws Exception {
        long f = folder("right click delete folder", 0);
        long childId = 900000000000L + Math.abs(System.nanoTime() % 10000000000L);
        ContentValues values = new ContentValues();
        values.put(NoteColumns.ID, childId); values.put(NoteColumns.PARENT_ID, f);
        resolver.insert(Notes.CONTENT_NOTE_URI, values);
        WorkingNote child = WorkingNote.load(context, childId);
        child.setWorkingText("folder child preserved"); assertTrue(child.saveNote());
        openHome(); waitRows(f);
        mouse(f, true);
        onMain(() -> popup().getMenu().performIdentifierAction(R.id.menu_delete_folder, 0));
        onMain(() -> ((AlertDialog) get(home, NotesListActivity.class, "mFolderDialog"))
                .getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
        assertEquals(0, RecycleBin.count(resolver));
        mouse(f, true);
        onMain(() -> popup().getMenu().performIdentifierAction(R.id.menu_delete_folder, 0));
        onMain(() -> ((AlertDialog) get(home, NotesListActivity.class, "mFolderDialog"))
                .getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        waitFor(() -> adapter().getCount() == 0 && !(Boolean) get(home, NotesListActivity.class, "mRecycleBusy"));
        assertEquals(2, RecycleBin.count(resolver));
        assertEquals("folder child preserved", WorkingNote.load(context, childId).getContent());
    }

}
