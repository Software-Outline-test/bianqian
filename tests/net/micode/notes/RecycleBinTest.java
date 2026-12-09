package net.micode.notes;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Instrumentation;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import android.appwidget.AppWidgetManager;
import android.content.ContentProviderClient;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.net.Uri;
import android.test.InstrumentationTestCase;
import android.test.RenamingDelegatingContext;
import android.test.mock.MockContentResolver;
import android.view.View;
import android.widget.ListView;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.Notes.TextNote;
import net.micode.notes.data.NotesDatabaseHelper;
import net.micode.notes.data.NotesProvider;
import net.micode.notes.gtask.data.Node;
import net.micode.notes.gtask.data.Task;
import net.micode.notes.gtask.data.TaskList;
import net.micode.notes.gtask.remote.RecycleBinSync;
import net.micode.notes.model.NoteEditSession;
import net.micode.notes.model.NoteTags;
import net.micode.notes.model.RecycleBin;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.tool.DataUtils;
import net.micode.notes.tool.RecycleBinEffects;
import net.micode.notes.ui.AlarmReceiver;
import net.micode.notes.ui.RecycleBinActivity;
import net.micode.notes.ui.NotesListActivity;
import net.micode.notes.ui.NotesListItem;

import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Real SQLite, isolated provider and high fixture IDs for UI reminder/widget isolation. */
public class RecycleBinTest extends InstrumentationTestCase {
    private Context context;
    private MockContentResolver resolver;
    private NotesDatabaseHelper helper;
    private FaultProvider provider;
    private RecycleBinActivity activity;
    private ContentProviderClient client;
    private NotesProvider liveProvider;
    private Object originalHelper;
    private NotesListActivity home;
    private SharedPreferences introductionPreferences;
    private boolean hadIntroduction, originalIntroduction;

    @Override protected void setUp() throws Exception {
        super.setUp();
        Context target = getInstrumentation().getTargetContext();
        resolver = new MockContentResolver(target);
        Context database = new RenamingDelegatingContext(target,
                "recycle_test_" + System.nanoTime() + "_");
        context = new ContextWrapper(database) {
            @Override public ContentResolver getContentResolver() { return resolver; }
        };
        helper = new NotesDatabaseHelper(context);
        provider = new FaultProvider();
        ProviderInfo info = new ProviderInfo();
        info.authority = Notes.AUTHORITY;
        provider.attachInfo(context, info);
        resolver.addProvider(Notes.AUTHORITY, provider);
        helper.getWritableDatabase();
    }

    @Override protected void tearDown() throws Exception {
        try {
            if (activity != null) {
                onMain(() -> activity.finish());
            }
            if (home != null) {
                onMain(() -> home.finish());
            }
            if (liveProvider != null) {
                set(liveProvider, NotesProvider.class, "mHelper", originalHelper);
                client.release();
            }
            String name = new File(helper.getWritableDatabase().getPath()).getName();
            helper.close();
            assertTrue(getInstrumentation().getTargetContext().deleteDatabase(name));
        } finally {
            if (introductionPreferences != null) {
                SharedPreferences.Editor editor = introductionPreferences.edit();
                if (hadIntroduction) {
                    editor.putBoolean("net.micode.notes.introduction", originalIntroduction);
                } else {
                    editor.remove("net.micode.notes.introduction");
                }
                editor.commit();
            }
            super.tearDown();
        }
    }

    public void testTrashPreservesContentAndHidesNormalQueries() {
        WorkingNote note = saved("unique recycled content", 0);
        note.setTags(NoteTags.STUDY | NoteTags.IMPORTANT);
        note.setBgColorId(2);
        note.setCheckListMode(TextNote.MODE_CHECK_LIST);
        note.setAlertDate(9000, false);
        assertTrue(note.saveNote());
        assertTrue(RecycleBin.trash(resolver, ids(note.getNoteId())).success);
        RecycleBin.Item item = RecycleBin.list(resolver).get(0);
        assertEquals(note.getNoteId(), item.id);
        assertEquals(0L, item.originalParent);
        assertTrue(item.deletedDate > 0);
        assertEquals(NoteTags.STUDY | NoteTags.IMPORTANT, item.tags);
        assertEquals(2, item.color);
        assertEquals(9000L, item.alertDate);
        assertEquals("unique recycled content", WorkingNote.load(context, item.id).getContent());
        assertFalse(DataUtils.visibleInNoteDatabase(resolver, item.id, Notes.TYPE_NOTE));
        try (Cursor cursor = resolver.query(Notes.CONTENT_NOTE_URI, null,
                NoteTags.filterSelection(), NoteTags.filterArguments(NoteTags.STUDY), null)) {
            assertEquals(0, cursor.getCount());
        }
        Uri search = Uri.parse("content://" + Notes.AUTHORITY + "/search")
                .buildUpon().appendQueryParameter("pattern", "unique recycled content").build();
        try (Cursor cursor = resolver.query(search, null, null, null, null)) {
            assertEquals(0, cursor.getCount());
        }
    }

    public void testRestoreToOriginalFolderPreservesChecklistAndTags() {
        long folder = folder("folder", 0);
        WorkingNote note = saved("√ done\n□ pending\n", folder);
        note.setCheckListMode(TextNote.MODE_CHECK_LIST);
        note.setTags(NoteTags.LIFE);
        assertTrue(note.saveNote());
        assertTrue(RecycleBin.trash(resolver, ids(note.getNoteId())).success);
        assertEquals(0, column(folder, NoteColumns.NOTES_COUNT));
        assertTrue(RecycleBin.restore(resolver, ids(note.getNoteId())).success);
        WorkingNote restored = WorkingNote.load(context, note.getNoteId());
        assertEquals(folder, restored.getFolderId());
        assertEquals("√ done\n□ pending\n", restored.getContent());
        assertEquals(TextNote.MODE_CHECK_LIST, restored.getCheckListMode());
        assertEquals(NoteTags.LIFE, restored.getTags());
        assertEquals(1, column(folder, NoteColumns.NOTES_COUNT));
        assertEquals(0, RecycleBin.count(resolver));
    }

    public void testBatchRestoreKeepsEachOriginalLocation() {
        long folder = folder("folder", 0);
        WorkingNote first = saved("first", folder);
        WorkingNote second = saved("second", 0);
        WorkingNote other = saved("other", 0);
        assertTrue(RecycleBin.trash(resolver, ids(first.getNoteId(), second.getNoteId())).success);
        assertTrue(RecycleBin.restore(resolver, ids(first.getNoteId(), second.getNoteId())).success);
        assertEquals(folder, WorkingNote.load(context, first.getNoteId()).getFolderId());
        assertEquals(0L, WorkingNote.load(context, second.getNoteId()).getFolderId());
        assertEquals("other", WorkingNote.load(context, other.getNoteId()).getContent());
    }

    public void testFolderRestoreDoesNotRestorePreviouslyDeletedNote() {
        long folder = folder("folder", 0);
        WorkingNote earlier = saved("deleted earlier", folder);
        assertTrue(RecycleBin.trash(resolver, ids(earlier.getNoteId())).success);
        long nested = folder("nested", folder);
        WorkingNote child = saved("current child", nested);
        assertTrue(RecycleBin.trash(resolver, ids(folder)).success);
        assertEquals(4, RecycleBin.count(resolver));
        assertTrue(RecycleBin.restore(resolver, ids(folder)).success);
        assertEquals(1, RecycleBin.count(resolver));
        assertFalse(DataUtils.visibleInNoteDatabase(resolver, earlier.getNoteId(), Notes.TYPE_NOTE));
        assertEquals(folder, column(nested, NoteColumns.PARENT_ID));
        assertEquals(nested, WorkingNote.load(context, child.getNoteId()).getFolderId());
    }

    public void testRestoringChildWhileFolderIsTrashedFallsBackToHome() {
        long folder = folder("folder", 0);
        WorkingNote child = saved("child", folder);
        assertTrue(RecycleBin.trash(resolver, ids(folder)).success);
        assertTrue(RecycleBin.restore(resolver, ids(child.getNoteId())).success);
        assertEquals(0L, WorkingNote.load(context, child.getNoteId()).getFolderId());
        assertTrue(RecycleBin.restore(resolver, ids(folder)).success);
        assertEquals(0L, WorkingNote.load(context, child.getNoteId()).getFolderId());
    }

    public void testMissingOriginalFolderFallsBackAndDeletedIdsAreNotReused() {
        WorkingNote child = saved("child", 0);
        long folder = folder("old folder", 0);
        ContentValues move = new ContentValues();
        move.put(NoteColumns.PARENT_ID, folder);
        resolver.update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, child.getNoteId()), move, null, null);
        assertTrue(RecycleBin.trash(resolver, ids(child.getNoteId())).success);
        assertTrue(RecycleBin.trash(resolver, ids(folder)).success);
        assertTrue(RecycleBin.purge(resolver, ids(folder)).success);
        long replacement = folder("new folder", 0);
        assertTrue(replacement > folder);
        assertTrue(RecycleBin.restore(resolver, ids(child.getNoteId())).success);
        assertEquals(0L, WorkingNote.load(context, child.getNoteId()).getFolderId());
    }

    public void testPurgeDeletesDataAndLeavesOtherNotesAlone() {
        WorkingNote removed = saved("removed", 0);
        WorkingNote other = saved("keep", 0);
        assertTrue(RecycleBin.trash(resolver, ids(removed.getNoteId())).success);
        assertTrue(RecycleBin.purge(resolver, ids(removed.getNoteId())).success);
        assertFalse(DataUtils.existInNoteDatabase(resolver, removed.getNoteId()));
        try (Cursor cursor = resolver.query(Notes.CONTENT_DATA_URI, null, "note_id=?",
                new String[] {String.valueOf(removed.getNoteId())}, null)) {
            assertEquals(0, cursor.getCount());
        }
        assertEquals("keep", WorkingNote.load(context, other.getNoteId()).getContent());
        assertEquals(0, RecycleBin.count(resolver));
    }

    public void testSyncedPurgeKeepsOnlySyncTombstone() {
        WorkingNote note = saved("private body", 0);
        change(note.getNoteId(), NoteColumns.GTASK_ID, "server-note");
        assertTrue(RecycleBin.trash(resolver, ids(note.getNoteId())).success);
        assertTrue(RecycleBin.purge(resolver, ids(note.getNoteId())).success);
        assertEquals(Notes.ID_TRASH_FOLER, column(note.getNoteId(), NoteColumns.PARENT_ID));
        assertEquals(0, RecycleBin.count(resolver));
        assertFalse(RecycleBin.restore(resolver, ids(note.getNoteId())).success);
        try (Cursor cursor = resolver.query(Notes.CONTENT_DATA_URI, null, "note_id=?",
                new String[] {String.valueOf(note.getNoteId())}, null)) {
            assertEquals(0, cursor.getCount());
        }
        try (Cursor cursor = resolver.query(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI,
                note.getNoteId()), new String[] {NoteColumns.SNIPPET, NoteColumns.GTASK_ID}, null, null, null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals("", cursor.getString(0));
            assertEquals("server-note", cursor.getString(1));
        }
    }

    public void testSystemInvalidAndMixedSelectionsDoNotChangeData() {
        WorkingNote note = saved("keep", 0);
        assertFalse(RecycleBin.trash(resolver, ids(0L)).success);
        assertFalse(RecycleBin.trash(resolver, ids(-4L)).success);
        assertFalse(RecycleBin.trash(resolver, ids(note.getNoteId(), Long.MAX_VALUE)).success);
        assertFalse(RecycleBin.restore(resolver, ids(note.getNoteId())).success);
        assertFalse(RecycleBin.purge(resolver, ids(note.getNoteId())).success);
        assertFalse(RecycleBin.trash(resolver, ids()).success);
        assertEquals(0, RecycleBin.count(resolver));
        assertTrue(DataUtils.visibleInNoteDatabase(resolver, note.getNoteId(), Notes.TYPE_NOTE));
    }

    public void testTrashBatchRollsBackAfterSecondUpdateFails() {
        WorkingNote first = saved("first", 0), second = saved("second", 0);
        provider.failUpdate = provider.updates + 2;
        assertFalse(RecycleBin.trash(resolver, ids(first.getNoteId(), second.getNoteId())).success);
        assertEquals(0, RecycleBin.count(resolver));
        assertTrue(DataUtils.visibleInNoteDatabase(resolver, first.getNoteId(), Notes.TYPE_NOTE));
        provider.failUpdate = 0;
        assertTrue(RecycleBin.trash(resolver, ids(first.getNoteId(), second.getNoteId())).success);
    }

    public void testRestoreBatchRollsBackAndCanRetry() {
        WorkingNote first = saved("first", 0), second = saved("second", 0);
        assertTrue(RecycleBin.trash(resolver, ids(first.getNoteId(), second.getNoteId())).success);
        provider.failUpdate = provider.updates + 2;
        assertFalse(RecycleBin.restore(resolver, ids(first.getNoteId(), second.getNoteId())).success);
        assertEquals(2, RecycleBin.count(resolver));
        provider.failUpdate = 0;
        assertTrue(RecycleBin.restore(resolver, ids(first.getNoteId(), second.getNoteId())).success);
    }

    public void testPurgeBatchRollsBackCascadedDataDeletion() {
        WorkingNote first = saved("first", 0), second = saved("second", 0);
        assertTrue(RecycleBin.trash(resolver, ids(first.getNoteId(), second.getNoteId())).success);
        provider.failDelete = provider.deletes + 2;
        assertFalse(RecycleBin.purge(resolver, ids(first.getNoteId(), second.getNoteId())).success);
        assertEquals(2, RecycleBin.count(resolver));
        assertEquals("first", WorkingNote.load(context, first.getNoteId()).getContent());
        assertEquals("second", WorkingNote.load(context, second.getNoteId()).getContent());
    }

    public void testPurgeUsesExplicitIdsAndDoesNotDeleteNewArrivals() {
        WorkingNote first = saved("first", 0);
        assertTrue(RecycleBin.trash(resolver, ids(first.getNoteId())).success);
        HashSet<Long> confirmed = ids(first.getNoteId());
        WorkingNote later = saved("later", 0);
        assertTrue(RecycleBin.trash(resolver, ids(later.getNoteId())).success);
        assertTrue(RecycleBin.purge(resolver, confirmed).success);
        assertEquals(1, RecycleBin.count(resolver));
        assertEquals(later.getNoteId(), RecycleBin.list(resolver).get(0).id);
    }

    public void testStaleEditorCannotSaveOrDiscardIntoRecycledNote() {
        WorkingNote note = saved("saved", 0);
        NoteEditSession checkpoint = note.beginEditSession();
        assertTrue(RecycleBin.trash(resolver, ids(note.getNoteId())).success);
        note.setWorkingText("stale editor");
        assertFalse(note.saveNote());
        assertFalse(note.discardChanges(checkpoint));
        assertEquals(1, RecycleBin.count(resolver));
        assertEquals("saved", WorkingNote.load(context, note.getNoteId()).getContent());
    }

    public void testRestoreDoesNotStealReusedWidgetBinding() {
        WorkingNote note = saved("old widget", 0);
        note.setWidgetId(73);
        note.setWidgetType(Notes.TYPE_WIDGET_2X);
        assertTrue(note.saveNote());
        assertTrue(RecycleBin.trash(resolver, ids(note.getNoteId())).success);
        WorkingNote other = saved("new widget", 0);
        other.setWidgetId(73);
        other.setWidgetType(Notes.TYPE_WIDGET_2X);
        assertTrue(other.saveNote());
        assertTrue(RecycleBin.restore(resolver, ids(note.getNoteId())).success);
        assertEquals(0, WorkingNote.load(context, note.getNoteId()).getWidgetId());
        assertEquals(73, WorkingNote.load(context, other.getNoteId()).getWidgetId());
    }

    public void testSyncFreezeProtectsFolderAndNewRemoteChildren() {
        long folder = folder("folder", 0);
        change(folder, NoteColumns.GTASK_ID, "folder-gid");
        WorkingNote child = saved("child", folder);
        change(child.getNoteId(), NoteColumns.GTASK_ID, "child-gid");
        assertTrue(RecycleBin.trash(resolver, ids(folder)).success);
        TaskList remoteFolder = new TaskList(); remoteFolder.setGid("folder-gid");
        Task childTask = new Task(); childTask.setGid("child-gid");
        Task unseen = new Task(); unseen.setGid("unseen-remote-child");
        remoteFolder.addChildTask(childTask); remoteFolder.addChildTask(unseen);
        Task other = new Task(); other.setGid("unrelated");
        Map<String, Node> nodes = new HashMap<String, Node>();
        nodes.put(remoteFolder.getGid(), remoteFolder); nodes.put(childTask.getGid(), childTask);
        nodes.put(unseen.getGid(), unseen); nodes.put(other.getGid(), other);
        Map<String, TaskList> folders = new HashMap<String, TaskList>();
        folders.put(remoteFolder.getGid(), remoteFolder);
        RecycleBinSync.exclude(resolver, nodes, folders);
        assertEquals(1, nodes.size());
        assertTrue(nodes.containsKey("unrelated"));
        assertEquals(2, RecycleBin.count(resolver));
    }

    public void testFolderPurgePreservesSeparatelyDeletedChildForLaterRestore() {
        long folder = folder("folder", 0);
        change(folder, NoteColumns.GTASK_ID, "folder-server");
        WorkingNote earlier = saved("earlier", folder);
        change(earlier.getNoteId(), NoteColumns.GTASK_ID, "old-server-note");
        assertTrue(RecycleBin.trash(resolver, ids(earlier.getNoteId())).success);
        assertTrue(RecycleBin.trash(resolver, ids(folder)).success);
        assertTrue(RecycleBin.purge(resolver, ids(folder)).success);
        assertEquals(1, RecycleBin.count(resolver));
        assertEquals("", RecycleBin.list(resolver).get(0).syncId);
        assertTrue(RecycleBin.restore(resolver, ids(earlier.getNoteId())).success);
        assertEquals("earlier", WorkingNote.load(context, earlier.getNoteId()).getContent());
        assertEquals(0L, WorkingNote.load(context, earlier.getNoteId()).getFolderId());
    }

    public void testV5UpgradePreservesBodyTagsAndSeedsIdAllocator() {
        WorkingNote note = saved("migration body", 0);
        note.setTags(NoteTags.STUDY); assertTrue(note.saveNote());
        SQLiteDatabase db = helper.getWritableDatabase();
        String create;
        try (Cursor cursor = db.rawQuery("SELECT sql FROM sqlite_master WHERE name='note'", null)) {
            assertTrue(cursor.moveToFirst()); create = cursor.getString(0);
        }
        ArrayList<String> triggers = new ArrayList<String>();
        try (Cursor cursor = db.rawQuery("SELECT name FROM sqlite_master WHERE type='trigger'", null)) {
            while (cursor.moveToNext()) { triggers.add(cursor.getString(0)); }
        }
        for (String trigger : triggers) { db.execSQL("DROP TRIGGER " + trigger); }
        db.execSQL("ALTER TABLE note RENAME TO note_v6_fixture");
        db.execSQL(create.replace(",recycled_date INTEGER NOT NULL DEFAULT 0", "")
                .replace(",recycle_parent_id INTEGER NOT NULL DEFAULT 0", "")
                .replace(",recycle_group TEXT NOT NULL DEFAULT ''", ""));
        StringBuilder columns = new StringBuilder();
        try (Cursor cursor = db.rawQuery("PRAGMA table_info(note)", null)) {
            while (cursor.moveToNext()) {
                if (columns.length() > 0) { columns.append(','); }
                columns.append(cursor.getString(1));
            }
        }
        db.execSQL("INSERT INTO note(" + columns + ") SELECT " + columns
                + " FROM note_v6_fixture WHERE _id<>-4");
        db.execSQL("DROP TABLE note_v6_fixture");
        db.execSQL("DROP TABLE note_id_allocator");
        db.setVersion(5); helper.close();
        helper = new NotesDatabaseHelper(context);
        set(provider, NotesProvider.class, "mHelper", helper);
        assertEquals(9, helper.getWritableDatabase().getVersion());
        assertEquals("migration body", WorkingNote.load(context, note.getNoteId()).getContent());
        assertEquals(NoteTags.STUDY, WorkingNote.load(context, note.getNoteId()).getTags());
        assertEquals(0, RecycleBin.count(resolver));
        assertTrue(RecycleBin.trash(resolver, ids(note.getNoteId())).success);
        assertTrue(RecycleBin.purge(resolver, ids(note.getNoteId())).success);
        assertTrue(saved("next", 0).getNoteId() > note.getNoteId());
    }

    public void testCardShowsTitleExcerptTagsAndReadOnlyPreview() throws Exception {
        WorkingNote note = highIdNote("同句覆盖\n判定覆盖\t短路求值");
        note.setTitle("白盒测试课堂笔记"); note.setTags(NoteTags.STUDY); assertTrue(note.saveNote());
        assertTrue(RecycleBin.trash(resolver, ids(note.getNoteId())).success);
        openPage(); waitCount(1);
        onMain(() -> {
            View row = recycleRow(note.getNoteId());
            assertEquals("白盒测试课堂笔记", ((android.widget.TextView) row.findViewById(
                    R.id.recycle_item_title)).getText().toString());
            assertEquals("同句覆盖 判定覆盖 短路求值", ((android.widget.TextView) row.findViewById(
                    R.id.recycle_item_excerpt)).getText().toString());
            View date = row.findViewById(R.id.recycle_item_meta);
            android.widget.TextView tags = (android.widget.TextView) row.findViewById(R.id.recycle_item_tags);
            assertSame(date.getParent(), tags.getParent());
            assertEquals(NoteTags.display(activity, NoteTags.STUDY), tags.getText().toString());
            row.findViewById(R.id.recycle_card).performClick();
            assertNotNull(dialog());
            dialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            assertNull(dialog());
        });
        assertEquals(1, RecycleBin.count(resolver));
        assertEquals("同句覆盖\n判定覆盖\t短路求值", WorkingNote.load(context, note.getNoteId()).getContent());
    }

    public void testCardRestoreActsImmediatelyAndOnlyOnClickedNote() throws Exception {
        WorkingNote first = highIdNote("first"), second = highIdNote("second");
        assertTrue(RecycleBin.trash(resolver, ids(first.getNoteId(), second.getNoteId())).success);
        openPage(); waitCount(2);
        onMain(() -> {
            recycleRow(first.getNoteId()).findViewById(R.id.recycle_item_restore).performClick();
            assertNull(dialog());
            // Repeated events during the pending operation must not affect another card.
            recycleRow(second.getNoteId()).findViewById(R.id.recycle_item_restore).performClick();
        });
        waitCount(1);
        assertTrue(DataUtils.visibleInNoteDatabase(resolver, first.getNoteId(), Notes.TYPE_NOTE));
        assertFalse(DataUtils.visibleInNoteDatabase(resolver, second.getNoteId(), Notes.TYPE_NOTE));
        assertEquals("second", RecycleBin.list(resolver).get(0).content);
    }

    public void testPermanentDeleteRequiresConfirmationAndLeavesOtherCardsAlone() throws Exception {
        WorkingNote first = highIdNote("delete target"), second = highIdNote("keep target");
        first.setTitle("待删除的便签"); assertTrue(first.saveNote());
        assertTrue(RecycleBin.trash(resolver, ids(first.getNoteId(), second.getNoteId())).success);
        openPage(); waitCount(2);
        onMain(() -> {
            recycleRow(first.getNoteId()).findViewById(R.id.recycle_item_delete).performClick();
            assertTrue(((android.widget.TextView) dialog().findViewById(R.id.recycle_confirm_message))
                    .getText().toString().contains("待删除的便签"));
            dialog().findViewById(R.id.recycle_confirm_cancel).performClick();
            assertNull(dialog());
        });
        assertEquals(2, RecycleBin.count(resolver));
        onMain(() -> {
            recycleRow(first.getNoteId()).findViewById(R.id.recycle_item_delete).performClick();
            dialog().findViewById(R.id.recycle_confirm_delete).performClick();
        });
        waitCount(1);
        assertFalse(DataUtils.existInNoteDatabase(resolver, first.getNoteId()));
        assertTrue(DataUtils.existInNoteDatabase(resolver, second.getNoteId()));
    }

    public void testEmptyPageAndBackNeedNoSelectionMode() throws Exception {
        openPage(); waitCount(0);
        onMain(() -> {
            assertEquals(View.VISIBLE, activity.findViewById(R.id.recycle_empty).getVisibility());
            assertEquals(View.GONE, activity.findViewById(R.id.recycle_list).getVisibility());
            assertEquals(activity.getString(R.string.recycle_title),
                    ((android.widget.TextView) activity.findViewById(R.id.recycle_heading)).getText().toString());
            ListView list = (ListView) activity.findViewById(R.id.recycle_list);
            assertNull(list.getOnItemLongClickListener());
            assertFalse(list.isLongClickable());
            activity.findViewById(R.id.recycle_back).performClick();
            assertTrue(activity.isFinishing());
        });
    }

    public void testLongPressDoesNotHideDirectActionsOrChangeData() throws Exception {
        WorkingNote note = highIdNote("direct controls");
        assertTrue(RecycleBin.trash(resolver, ids(note.getNoteId())).success);
        openPage(); waitCount(1);
        onMain(() -> {
            View row = recycleRow(note.getNoteId());
            assertFalse(row.findViewById(R.id.recycle_card).performLongClick());
            assertNull(dialog());
            assertTrue(row.findViewById(R.id.recycle_item_restore).isEnabled());
            assertTrue(row.findViewById(R.id.recycle_item_delete).isEnabled());
            assertNull(((ListView) activity.findViewById(R.id.recycle_list)).getOnItemLongClickListener());
        });
        assertEquals(1, RecycleBin.count(resolver));
    }

    public void testCardActionsRemainAvailableAfterRecreation() throws Exception {
        WorkingNote note = highIdNote("recreation");
        assertTrue(RecycleBin.trash(resolver, ids(note.getNoteId())).success);
        openPage(); waitCount(1);
        Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(
                RecycleBinActivity.class.getName(), null, false);
        try {
            onMain(() -> activity.recreate());
            Activity recreated = getInstrumentation().waitForMonitorWithTimeout(monitor, 5000);
            assertNotNull(recreated); activity = (RecycleBinActivity) recreated;
            waitCount(1);
            onMain(() -> {
                View row = recycleRow(note.getNoteId());
                assertTrue(row.findViewById(R.id.recycle_item_restore).isEnabled());
                assertTrue(row.findViewById(R.id.recycle_item_delete).isEnabled());
            });
        } finally { getInstrumentation().removeMonitor(monitor); }
    }

    public void testFolderCardRestoresItsDeletedChildren() throws Exception {
        long folder = folder("恢复文件夹", Notes.ID_ROOT_FOLDER);
        WorkingNote child = highIdNote("folder child");
        ContentValues parent = new ContentValues(); parent.put(NoteColumns.PARENT_ID, folder);
        resolver.update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, child.getNoteId()), parent, null, null);
        assertTrue(RecycleBin.trash(resolver, ids(folder)).success);
        openPage(); waitCount(2);
        onMain(() -> recycleRow(folder).findViewById(R.id.recycle_item_restore).performClick());
        waitCount(0);
        assertEquals(folder, WorkingNote.load(context, child.getNoteId()).getFolderId());
        assertEquals("folder child", WorkingNote.load(context, child.getNoteId()).getContent());
    }

    public void testFutureReminderRestoresAndIsCancelledWhenRecycledAgain() {
        Context target = getInstrumentation().getTargetContext();
        WorkingNote note = highIdNote("future reminder");
        note.setAlertDate(System.currentTimeMillis() + 3600000L, false);
        assertTrue(note.saveNote());
        Intent alarm = new Intent(target, AlarmReceiver.class);
        alarm.setData(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, note.getNoteId()));
        try {
            RecycleBin.Result removed = RecycleBin.trash(resolver, ids(note.getNoteId()));
            assertTrue(RecycleBinEffects.apply(target, removed, false));
            assertNull(PendingIntent.getBroadcast(target, 0, alarm, PendingIntent.FLAG_NO_CREATE));
            RecycleBin.Result restored = RecycleBin.restore(resolver, ids(note.getNoteId()));
            assertTrue(RecycleBinEffects.apply(target, restored, true));
            assertNotNull(PendingIntent.getBroadcast(target, 0, alarm, PendingIntent.FLAG_NO_CREATE));
            removed = RecycleBin.trash(resolver, ids(note.getNoteId()));
            assertTrue(RecycleBinEffects.apply(target, removed, false));
            assertNull(PendingIntent.getBroadcast(target, 0, alarm, PendingIntent.FLAG_NO_CREATE));
        } finally {
            PendingIntent pending = PendingIntent.getBroadcast(target, 0, alarm, PendingIntent.FLAG_NO_CREATE);
            if (pending != null) {
                ((AlarmManager) target.getSystemService(Context.ALARM_SERVICE)).cancel(pending);
                pending.cancel();
            }
        }
    }

    public void testExpiredReminderDoesNotFireOnRestore() {
        Context target = getInstrumentation().getTargetContext();
        WorkingNote note = highIdNote("expired reminder");
        note.setAlertDate(System.currentTimeMillis() - 60000L, false);
        assertTrue(note.saveNote());
        assertTrue(RecycleBin.trash(resolver, ids(note.getNoteId())).success);
        RecycleBin.Result restored = RecycleBin.restore(resolver, ids(note.getNoteId()));
        assertTrue(RecycleBinEffects.apply(target, restored, true));
        Intent alarm = new Intent(target, AlarmReceiver.class);
        alarm.setData(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, note.getNoteId()));
        assertNull(PendingIntent.getBroadcast(target, 0, alarm, PendingIntent.FLAG_NO_CREATE));
        assertEquals(note.getAlertDate(), WorkingNote.load(context, note.getNoteId()).getAlertDate());
    }

    public void testMoreOptionsReturnsAfterCancellingSelection() throws Exception {
        WorkingNote note = highIdNote("selection cancellation");
        openHome();
        selectHomeNote(note.getNoteId());
        onMain(() -> {
            home.findViewById(R.id.selection_cancel).performClick();
        });
        onMain(() -> {
            assertEquals(View.VISIBLE, home.findViewById(R.id.more_options).getVisibility());
            assertTrue(home.findViewById(R.id.more_options).isShown());
            assertTrue(home.findViewById(R.id.more_options).isClickable());
            assertEquals(View.VISIBLE, home.findViewById(R.id.btn_new_note).getVisibility());
        });
        assertTrue(DataUtils.visibleInNoteDatabase(resolver, note.getNoteId(), Notes.TYPE_NOTE));
    }

    public void testMoreOptionsReturnsAfterDeletionAndOpensRecycleBin() throws Exception {
        WorkingNote note = highIdNote("deleted from home selection");
        openHome();
        selectHomeNote(note.getNoteId());
        onMain(() -> {
            home.findViewById(R.id.selection_delete).performClick();
            ((AlertDialog) get(home, NotesListActivity.class, "mFolderDialog"))
                    .getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        long end = android.os.SystemClock.uptimeMillis() + 5000;
        while (android.os.SystemClock.uptimeMillis() < end) {
            final boolean[] busy = new boolean[1];
            onMain(() -> busy[0] = (Boolean) get(home, NotesListActivity.class, "mRecycleBusy"));
            if (!busy[0]) { break; }
            android.os.SystemClock.sleep(30);
        }
        onMain(() -> {
            assertFalse((Boolean) get(home, NotesListActivity.class, "mRecycleBusy"));
            assertEquals(View.VISIBLE, home.findViewById(R.id.more_options).getVisibility());
            assertTrue(home.findViewById(R.id.more_options).isShown());
            home.findViewById(R.id.more_options).performClick();
        });
        assertEquals(1, RecycleBin.count(resolver));
        if (android.os.Build.VERSION.SDK_INT >= 18) {
            Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(
                    RecycleBinActivity.class.getName(), null, false);
            try {
                assertTrue(getInstrumentation().invokeMenuActionSync(home, R.id.menu_recycle_bin, 0));
                activity = (RecycleBinActivity) monitor.waitForActivityWithTimeout(5000);
                assertNotNull(activity);
                waitCount(1);
            } finally {
                getInstrumentation().removeMonitor(monitor);
            }
        }
    }

    private void openHome() throws Exception {
        Context target = getInstrumentation().getTargetContext();
        client = target.getContentResolver().acquireContentProviderClient(Notes.CONTENT_NOTE_URI);
        liveProvider = (NotesProvider) client.getLocalContentProvider();
        originalHelper = get(liveProvider, NotesProvider.class, "mHelper");
        set(liveProvider, NotesProvider.class, "mHelper", helper);
        introductionPreferences = PreferenceManager.getDefaultSharedPreferences(target);
        hadIntroduction = introductionPreferences.contains("net.micode.notes.introduction");
        originalIntroduction = introductionPreferences.getBoolean("net.micode.notes.introduction", false);
        introductionPreferences.edit().putBoolean("net.micode.notes.introduction", true).commit();
        Intent intent = new Intent(target, NotesListActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        home = (NotesListActivity) getInstrumentation().startActivitySync(intent);
    }

    private void selectHomeNote(long noteId) {
        long end = android.os.SystemClock.uptimeMillis() + 5000;
        final boolean[] ready = new boolean[1];
        while (android.os.SystemClock.uptimeMillis() < end) {
            onMain(() -> {
                ListView list = (ListView) home.findViewById(R.id.notes_list);
                ready[0] = list.getChildCount() > 0 && list.getChildAt(0) instanceof NotesListItem;
            });
            if (ready[0]) { break; }
            android.os.SystemClock.sleep(30);
        }
        assertTrue(ready[0]);
        onMain(() -> {
            ListView list = (ListView) home.findViewById(R.id.notes_list);
            home.onItemLongClick(list, list.getChildAt(0), 0, noteId);
            assertEquals(View.GONE, home.findViewById(R.id.more_options).getVisibility());
        });
    }

    private WorkingNote saved(String body, long folder) {
        WorkingNote note = WorkingNote.createEmptyNote(context, folder,
                AppWidgetManager.INVALID_APPWIDGET_ID, Notes.TYPE_WIDGET_INVALIDE, 0);
        note.setWorkingText(body); assertTrue(note.saveNote()); return note;
    }
    private long folder(String name, long parent) {
        ContentValues values = new ContentValues();
        values.put(NoteColumns.TYPE, Notes.TYPE_FOLDER); values.put(NoteColumns.SNIPPET, name);
        values.put(NoteColumns.PARENT_ID, parent);
        return ContentUris.parseId(resolver.insert(Notes.CONTENT_NOTE_URI, values));
    }
    private WorkingNote highIdNote(String body) {
        long id = 900000000000L + Math.abs(System.nanoTime() % 100000000000L);
        ContentValues values = new ContentValues(); values.put(NoteColumns.ID, id);
        resolver.insert(Notes.CONTENT_NOTE_URI, values);
        WorkingNote note = WorkingNote.load(context, id); note.setWorkingText(body);
        assertTrue(note.saveNote()); return note;
    }
    private HashSet<Long> ids(Long... ids) { return new HashSet<Long>(Arrays.asList(ids)); }
    private void change(long id, String key, String value) {
        ContentValues values = new ContentValues(); values.put(key, value);
        resolver.update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id), values, null, null);
    }
    private long column(long id, String name) {
        try (Cursor cursor = resolver.query(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id),
                new String[] {name}, null, null, null)) {
            assertTrue(cursor.moveToFirst()); return cursor.getLong(0);
        }
    }
    private void openPage() throws Exception {
        Context target = getInstrumentation().getTargetContext();
        client = target.getContentResolver().acquireContentProviderClient(Notes.CONTENT_NOTE_URI);
        liveProvider = (NotesProvider) client.getLocalContentProvider();
        originalHelper = get(liveProvider, NotesProvider.class, "mHelper");
        set(liveProvider, NotesProvider.class, "mHelper", helper);
        Intent intent = new Intent(target, RecycleBinActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity = (RecycleBinActivity) getInstrumentation().startActivitySync(intent);
    }
    private View recycleRow(long id) {
        ListView list = (ListView) activity.findViewById(R.id.recycle_list);
        for (int i = 0; i < list.getChildCount(); i++) {
            if (list.getAdapter().getItemId(list.getFirstVisiblePosition() + i) == id) { return list.getChildAt(i); }
        }
        throw new AssertionError("Recycle card not visible: " + id);
    }
    private void waitCount(int count) {
        long end = android.os.SystemClock.uptimeMillis() + 5000;
        final boolean[] ready = new boolean[1];
        while (android.os.SystemClock.uptimeMillis() < end) {
            onMain(() -> ready[0] = ((List<?>) get(activity, RecycleBinActivity.class, "mItems")).size() == count
                    && !(Boolean) get(activity, RecycleBinActivity.class, "mBusy")
                    && !(Boolean) get(activity, RecycleBinActivity.class, "mLoading"));
            if (ready[0]) { return; }
            android.os.SystemClock.sleep(30);
        }
        fail("Recycle list did not reach expected count " + count);
    }
    private AlertDialog dialog() { return (AlertDialog) get(activity, RecycleBinActivity.class, "mDialog"); }

    private void onMain(Runnable action) {
        final Throwable[] error = new Throwable[1];
        getInstrumentation().runOnMainSync(() -> { try { action.run(); } catch (Throwable e) { error[0] = e; } });
        getInstrumentation().waitForIdleSync();
        if (error[0] != null) { throw new AssertionError(error[0]); }
    }
    private static Object get(Object object, Class<?> owner, String name) {
        try { Field field = owner.getDeclaredField(name); field.setAccessible(true); return field.get(object); }
        catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
    private static void set(Object object, Class<?> owner, String name, Object value) {
        try { Field field = owner.getDeclaredField(name); field.setAccessible(true); field.set(object, value); }
        catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
    private class FaultProvider extends NotesProvider {
        int updates, deletes, failUpdate, failDelete;
        @Override public boolean onCreate() { set(this, NotesProvider.class, "mHelper", helper); return true; }
        @Override public int update(Uri uri, ContentValues values, String where, String[] args) {
            int result = super.update(uri, values, where, args);
            if (++updates == failUpdate) { throw new SQLiteException("Injected recycle update failure"); }
            return result;
        }
        @Override public int delete(Uri uri, String where, String[] args) {
            int result = super.delete(uri, where, args);
            if (++deletes == failDelete) { throw new SQLiteException("Injected recycle delete failure"); }
            return result;
        }
    }
}
