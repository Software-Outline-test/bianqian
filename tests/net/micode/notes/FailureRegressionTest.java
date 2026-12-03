package net.micode.notes;

import android.appwidget.AppWidgetManager;
import android.content.ContentProviderOperation;
import android.content.ContentProviderResult;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.OperationApplicationException;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.sqlite.SQLiteException;
import android.net.Uri;
import android.test.InstrumentationTestCase;
import android.test.RenamingDelegatingContext;
import android.test.mock.MockContentResolver;
import android.widget.EditText;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.DataColumns;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.Notes.TextNote;
import net.micode.notes.data.NotesDatabaseHelper;
import net.micode.notes.data.NotesProvider;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.tool.DataUtils;
import net.micode.notes.ui.NoteEditActivity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;

/** Uses a renamed SQLite database and injected failures; never deletes user notes. */
public class FailureRegressionTest extends InstrumentationTestCase {
    private MockContentResolver resolver;
    private Context context;
    private FailureProvider provider;
    private NotesDatabaseHelper helper;
    private NoteEditActivity activity;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        Context target = getInstrumentation().getTargetContext();
        resolver = new MockContentResolver(target);
        Context databaseContext = new RenamingDelegatingContext(target,
                "failure_regression_" + System.nanoTime() + "_");
        context = new ContextWrapper(databaseContext) {
            @Override public ContentResolver getContentResolver() {
                return resolver;
            }
        };
        helper = new NotesDatabaseHelper(context);
        provider = new FailureProvider();
        ProviderInfo info = new ProviderInfo();
        info.authority = Notes.AUTHORITY;
        provider.attachInfo(context, info);
        resolver.addProvider(Notes.AUTHORITY, provider);
        helper.getWritableDatabase();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (activity != null) {
                getInstrumentation().runOnMainSync(() -> activity.finish());
                getInstrumentation().waitForIdleSync();
            }
            String databaseName = new File(helper.getWritableDatabase().getPath()).getName();
            helper.close();
            assertTrue(getInstrumentation().getTargetContext().deleteDatabase(databaseName));
        } finally {
            super.tearDown();
        }
    }

    public void testNewNoteAndBodyCommitTogether() {
        WorkingNote note = note("new body");
        assertTrue(note.saveNote());
        assertTrue(note.getNoteId() > 0);
        assertEquals("new body", WorkingNote.load(context, note.getNoteId()).getContent());
        assertEquals(1, count(Notes.CONTENT_NOTE_URI, "_id>0", null));
        assertEquals(1, count(Notes.CONTENT_DATA_URI, null, null));
        assertFalse(note.hasUnsavedChanges());
    }

    public void testFirstSaveRollsBackEvenAfterBodyInsertAndCanRetry() {
        WorkingNote note = note("retry body");
        provider.failAfterDataInsert = true;
        assertFalse(note.saveNote());
        assertEquals(0L, note.getNoteId());
        assertEquals(0, count(Notes.CONTENT_NOTE_URI, "_id>0", null));
        assertEquals(0, count(Notes.CONTENT_DATA_URI, null, null));
        assertTrue(note.hasUnsavedChanges());
        provider.failAfterDataInsert = false;
        assertTrue(note.saveNote());
        assertFalse(note.hasUnsavedChanges());
        assertEquals(1, count(Notes.CONTENT_NOTE_URI, "_id>0", null));
        assertEquals("retry body", WorkingNote.load(context, note.getNoteId()).getContent());
    }

    public void testExistingSaveRollsBackMetadataAndBodyOnMissingRow() {
        WorkingNote note = saved("old body");
        long textId = onlyDataId(note.getNoteId());
        int oldColor = note.getBgColorId();
        resolver.delete(ContentUris.withAppendedId(Notes.CONTENT_DATA_URI, textId), null, null);
        note.setWorkingText("new body");
        note.setBgColorId(oldColor == 0 ? 1 : 0);
        assertFalse(note.saveNote());
        assertTrue(note.hasUnsavedChanges());
        assertEquals(oldColor, integerColumn(note.getNoteId(), NoteColumns.BG_COLOR_ID));
        ContentValues restored = new ContentValues();
        restored.put(DataColumns.ID, textId);
        restored.put(DataColumns.NOTE_ID, note.getNoteId());
        restored.put(DataColumns.MIME_TYPE, TextNote.CONTENT_ITEM_TYPE);
        restored.put(DataColumns.CONTENT, "old body");
        resolver.insert(Notes.CONTENT_DATA_URI, restored);
        assertTrue(note.saveNote());
        assertEquals("new body", WorkingNote.load(context, note.getNoteId()).getContent());
    }

    public void testCallAndTextInsertFailureRollsBackEverything() {
        WorkingNote note = note("call body");
        note.convertToCallNote("1234567", 1000);
        provider.failOnCallInsert = true;
        assertFalse(note.saveNote());
        assertEquals(0L, note.getNoteId());
        assertEquals(0, count(Notes.CONTENT_NOTE_URI, "_id>0", null));
        assertEquals(0, count(Notes.CONTENT_DATA_URI, null, null));
        provider.failOnCallInsert = false;
        assertTrue(note.saveNote());
        assertEquals(2, count(Notes.CONTENT_DATA_URI, null, null));
    }

    public void testBlankNewNoteDoesNotCreateRows() {
        WorkingNote note = note("  \n  ");
        assertFalse(note.hasUnsavedChanges());
        assertFalse(note.saveNote());
        assertEquals(0, count(Notes.CONTENT_NOTE_URI, "_id>0", null));
    }

    public void testClearingExistingNoteStillPersists() {
        WorkingNote note = saved("old body");
        note.setWorkingText("");
        assertTrue(note.hasUnsavedChanges());
        assertTrue(note.saveNote());
        assertEquals("", WorkingNote.load(context, note.getNoteId()).getContent());
    }

    public void testSettingOnlyChangeIsDirtyAndPersists() {
        WorkingNote note = saved("body");
        note.setBgColorId(1);
        assertTrue(note.hasUnsavedChanges());
        assertTrue(note.saveNote());
        assertEquals(1, WorkingNote.load(context, note.getNoteId()).getBgColorId());
    }

    public void testRepeatedFailedFirstSaveLeavesNoDuplicateRows() {
        WorkingNote note = note("retry repeatedly");
        provider.failAfterDataInsert = true;
        assertFalse(note.saveNote());
        assertFalse(note.saveNote());
        assertEquals(0, count(Notes.CONTENT_NOTE_URI, "_id>0", null));
        provider.failAfterDataInsert = false;
        assertTrue(note.saveNote());
        assertFalse(note.saveNote());
        assertEquals(1, count(Notes.CONTENT_NOTE_URI, "_id>0", null));
        assertEquals(1, count(Notes.CONTENT_DATA_URI, null, null));
    }

    public void testExistingBodyUpdateAndTrashMovePreserveContent() {
        WorkingNote note = saved("before");
        long id = note.getNoteId();
        note.setWorkingText("after");
        assertTrue(note.saveNote());
        assertEquals(id, note.getNoteId());
        assertEquals(1, count(Notes.CONTENT_DATA_URI, null, null));
        assertEquals("after", WorkingNote.load(context, id).getContent());
        assertTrue(DataUtils.batchMoveToFolder(resolver, ids(id), Notes.ID_TRASH_FOLER));
        assertEquals(Notes.ID_TRASH_FOLER, integerColumn(id, NoteColumns.PARENT_ID));
        assertEquals("after", WorkingNote.load(context, id).getContent());
    }

    public void testBatchMoveRollsBackOnMissingSecondNote() {
        WorkingNote note = saved("body");
        long folder = createFolder();
        assertFalse(DataUtils.batchMoveToFolder(resolver, ids(note.getNoteId(), Long.MAX_VALUE),
                folder));
        assertEquals(Notes.ID_ROOT_FOLDER,
                integerColumn(note.getNoteId(), NoteColumns.PARENT_ID));
        assertTrue(DataUtils.batchMoveToFolder(resolver, ids(note.getNoteId()), folder));
        assertEquals(folder, (long) integerColumn(note.getNoteId(), NoteColumns.PARENT_ID));
    }

    public void testBatchDeleteRollsBackOnMissingSecondNote() {
        WorkingNote note = saved("body");
        assertFalse(DataUtils.batchDeleteNotes(resolver, ids(note.getNoteId(), Long.MAX_VALUE)));
        assertEquals(1, count(Notes.CONTENT_NOTE_URI, "_id>0", null));
        assertEquals("body", WorkingNote.load(context, note.getNoteId()).getContent());
        assertTrue(DataUtils.batchDeleteNotes(resolver, ids(note.getNoteId())));
        assertEquals(0, count(Notes.CONTENT_NOTE_URI, "_id>0", null));
        assertEquals(0, count(Notes.CONTENT_DATA_URI, null, null));
        long folder = createFolder();
        WorkingNote child = saved("folder child");
        assertTrue(DataUtils.batchMoveToFolder(resolver, ids(child.getNoteId()), folder));
        assertTrue(DataUtils.batchDeleteNotes(resolver, ids(folder)));
        assertEquals(0, count(Notes.CONTENT_NOTE_URI, "_id>0", null));
        assertEquals(0, count(Notes.CONTENT_DATA_URI, null, null));
    }

    public void testRuntimeFailuresReturnFalseAndKeepRows() {
        WorkingNote note = saved("body");
        provider.failBatch = true;
        assertFalse(DataUtils.batchDeleteNotes(resolver, ids(note.getNoteId())));
        assertFalse(DataUtils.batchMoveToFolder(resolver, ids(note.getNoteId()), 99));
        assertEquals(1, count(Notes.CONTENT_NOTE_URI, "_id>0", null));
    }

    public void testSystemFolderAndEmptyBatchRules() {
        assertFalse(DataUtils.batchDeleteNotes(resolver, ids((long) Notes.ID_CALL_RECORD_FOLDER)));
        assertFalse(DataUtils.batchMoveToFolder(resolver, ids((long) Notes.ID_ROOT_FOLDER), 5));
        assertTrue(DataUtils.batchDeleteNotes(resolver, ids()));
        assertTrue(DataUtils.batchMoveToFolder(resolver, ids(), 5));
    }

    public void testEditorExplicitSaveKeepsUnsavedNoteOnSaveFailure() throws Exception {
        WorkingNote note = note("not saved");
        openEditor(note);
        provider.failBatch = true;
        onMain(() -> invoke(activity, "saveCheckpointOrShowError"));
        assertFalse(activity.isFinishing());
        assertTrue(note.hasUnsavedChanges());
        assertEquals("not saved", note.getContent());
        assertEquals(0, count(Notes.CONTENT_NOTE_URI, "_id>0", null));
    }

    public void testEditorResumeDoesNotHideFailedSave() throws Exception {
        WorkingNote note = saved("before");
        openEditor(note);
        provider.failBatch = true;
        onMain(() -> {
            ((EditText) activity.findViewById(R.id.note_edit_view)).setText("after");
            getInstrumentation().callActivityOnPause(activity);
            getInstrumentation().callActivityOnResume(activity);
            assertEquals(Boolean.FALSE, invoke(activity, "saveNoteOrShowError"));
            assertFalse(activity.isFinishing());
        });
        assertTrue(note.hasUnsavedChanges());
        assertEquals("before", WorkingNote.load(context, note.getNoteId()).getContent());
        provider.failBatch = false;
        onMain(() -> assertEquals(Boolean.TRUE, invoke(activity, "saveNoteOrShowError")));
        assertFalse(note.hasUnsavedChanges());
        assertEquals("after", WorkingNote.load(context, note.getNoteId()).getContent());
    }

    public void testEditorSaveHandlesSettingOnlyChange() throws Exception {
        WorkingNote note = saved("body");
        openEditor(note);
        onMain(() -> {
            note.setBgColorId(1);
            assertEquals(Boolean.TRUE, invoke(activity, "saveNoteOrShowError"));
        });
        assertEquals(1, WorkingNote.load(context, note.getNoteId()).getBgColorId());
    }

    public void testEditorHasAttachmentsAndNoCreateOrDeleteMenu() throws Exception {
        openEditor(saved("body"));
        onMain(() -> {
            android.widget.PopupMenu popup = new android.widget.PopupMenu(activity, activity.findViewById(R.id.more_options));
            activity.onPrepareOptionsMenu(popup.getMenu());
            assertNull(popup.getMenu().findItem(R.id.menu_new_note));
            for (int i = 0; i < popup.getMenu().size(); i++) {
                assertFalse(getInstrumentation().getTargetContext().getString(R.string.menu_delete)
                        .contentEquals(popup.getMenu().getItem(i).getTitle()));
            }
            assertNotNull(popup.getMenu().findItem(R.id.menu_attachments));
        });
    }

    private WorkingNote note(String content) {
        WorkingNote result = WorkingNote.createEmptyNote(context, Notes.ID_ROOT_FOLDER,
                AppWidgetManager.INVALID_APPWIDGET_ID, Notes.TYPE_WIDGET_INVALIDE, 0);
        result.setWorkingText(content);
        return result;
    }

    private WorkingNote saved(String content) {
        WorkingNote result = note(content);
        assertTrue(result.saveNote());
        return result;
    }

    private long createFolder() {
        ContentValues values = new ContentValues();
        values.put(NoteColumns.TYPE, Notes.TYPE_FOLDER);
        return ContentUris.parseId(resolver.insert(Notes.CONTENT_NOTE_URI, values));
    }

    private int count(Uri uri, String where, String[] args) {
        try (Cursor c = resolver.query(uri, new String[] {"COUNT(*)"}, where, args, null)) {
            assertTrue(c.moveToFirst());
            return c.getInt(0);
        }
    }

    private long onlyDataId(long noteId) {
        try (Cursor c = resolver.query(Notes.CONTENT_DATA_URI, new String[] {DataColumns.ID},
                DataColumns.NOTE_ID + "=?", new String[] {String.valueOf(noteId)}, null)) {
            assertTrue(c.moveToFirst());
            return c.getLong(0);
        }
    }

    private int integerColumn(long noteId, String column) {
        try (Cursor c = resolver.query(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, noteId),
                new String[] {column}, null, null, null)) {
            assertTrue(c.moveToFirst());
            return c.getInt(0);
        }
    }

    private HashSet<Long> ids(Long... values) {
        HashSet<Long> result = new LinkedHashSet<Long>();
        for (Long value : values) {
            result.add(value);
        }
        return result;
    }

    private void openEditor(WorkingNote note) throws Exception {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), NoteEditActivity.class);
        intent.setAction(Intent.ACTION_INSERT_OR_EDIT);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity = (NoteEditActivity) getInstrumentation().startActivitySync(intent);
        onMain(() -> {
            setField(activity, "mWorkingNote", note);
            invoke(activity, "initNoteScreen");
        });
    }

    private void onMain(Runnable action) {
        getInstrumentation().runOnMainSync(action);
        getInstrumentation().waitForIdleSync();
    }

    private static Object invoke(Object object, String name) {
        try {
            Method method = object.getClass().getDeclaredMethod(name);
            method.setAccessible(true);
            return method.invoke(object);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static Object getField(Object object, String name) {
        try {
            Field field = object.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(object);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void setField(Object object, String name, Object value) {
        try {
            Field field = object.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(object, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private class FailureProvider extends NotesProvider {
        boolean failAfterDataInsert;
        boolean failOnCallInsert;
        boolean failBatch;

        @Override public boolean onCreate() {
            try {
                Field field = NotesProvider.class.getDeclaredField("mHelper");
                field.setAccessible(true);
                field.set(this, helper);
                return true;
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }

        @Override public Uri insert(Uri uri, ContentValues values) {
            Uri result = super.insert(uri, values);
            boolean data = uri.equals(Notes.CONTENT_DATA_URI);
            if (data && (failAfterDataInsert || (failOnCallInsert
                    && Notes.CallNote.CONTENT_ITEM_TYPE.equals(values.getAsString(DataColumns.MIME_TYPE))))) {
                throw new SQLiteException("Injected data insert failure");
            }
            return result;
        }

        @Override public ContentProviderResult[] applyBatch(
                ArrayList<ContentProviderOperation> operations) throws OperationApplicationException {
            if (failBatch) {
                throw new SQLiteException("Injected batch failure");
            }
            return super.applyBatch(operations);
        }
    }
}
