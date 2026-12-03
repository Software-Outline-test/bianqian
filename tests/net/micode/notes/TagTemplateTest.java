package net.micode.notes;

import android.app.AlertDialog;
import android.app.Instrumentation;
import android.appwidget.AppWidgetManager;
import android.content.ContentProviderOperation;
import android.content.ContentProviderResult;
import android.content.ContentProviderClient;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.OperationApplicationException;
import android.content.SharedPreferences;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.test.InstrumentationTestCase;
import android.test.RenamingDelegatingContext;
import android.test.mock.MockContentResolver;
import android.view.Menu;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.Notes.TextNote;
import net.micode.notes.data.NotesDatabaseHelper;
import net.micode.notes.data.NotesProvider;
import net.micode.notes.model.NoteTags;
import net.micode.notes.model.NoteTemplate;
import net.micode.notes.model.NoteEditSession;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.ui.NoteEditActivity;
import net.micode.notes.ui.NoteItemData;
import net.micode.notes.tool.NotePreview;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;

/** Exercises real SQLite transactions and editor handlers against a disposable database. */
public class TagTemplateTest extends InstrumentationTestCase {
    private MockContentResolver resolver;
    private Context context;
    private NotesDatabaseHelper helper;
    private TestProvider provider;
    private NoteEditActivity activity;
    private SharedPreferences preferences;
    private boolean hadPromptPreference;
    private boolean originalPromptPreference;

    @Override protected void setUp() throws Exception {
        super.setUp();
        Context target = getInstrumentation().getTargetContext();
        preferences = target.getSharedPreferences("note_features", Context.MODE_PRIVATE);
        hadPromptPreference = preferences.contains("template_prompt_seen");
        originalPromptPreference = preferences.getBoolean("template_prompt_seen", false);
        preferences.edit().putBoolean("template_prompt_seen", true).commit();
        resolver = new MockContentResolver(target);
        Context databaseContext = new RenamingDelegatingContext(target,
                "tag_template_test_" + System.nanoTime() + "_");
        context = new ContextWrapper(databaseContext) {
            @Override public ContentResolver getContentResolver() {
                return resolver;
            }
        };
        helper = new NotesDatabaseHelper(context);
        provider = new TestProvider();
        ProviderInfo info = new ProviderInfo();
        info.authority = Notes.AUTHORITY;
        provider.attachInfo(context, info);
        resolver.addProvider(Notes.AUTHORITY, provider);
        helper.getWritableDatabase();
    }

    @Override protected void tearDown() throws Exception {
        try {
            closeEditor();
            String name = new File(helper.getWritableDatabase().getPath()).getName();
            helper.close();
            assertTrue(getInstrumentation().getTargetContext().deleteDatabase(name));
        } finally {
            SharedPreferences.Editor editor = preferences.edit();
            if (hadPromptPreference) {
                editor.putBoolean("template_prompt_seen", originalPromptPreference);
            } else {
                editor.remove("template_prompt_seen");
            }
            editor.commit();
            super.tearDown();
        }
    }

    public void testEightTagsAndIndependentChoices() {
        assertEquals(8, NoteTags.names(context).length);
        assertEquals(NoteTags.ALL, NoteTags.fromChecked(NoteTags.checked(NoteTags.ALL)));
        assertEquals(NoteTags.STUDY | NoteTags.IMPORTANT,
                NoteTags.fromChecked(NoteTags.checked(NoteTags.STUDY | NoteTags.IMPORTANT)));
        assertEquals("", NoteTags.display(context, 0));
    }

    public void testUnknownTagBitsRejected() {
        for (int mask : new int[] {-1, 256, 512}) {
            try {
                NoteTags.validate(mask);
                fail("Unknown bits accepted");
            } catch (IllegalArgumentException expected) {
                // Invalid values must never become stored categories.
            }
        }
    }

    public void testFiveBlankTemplatesAndCategoryMapping() {
        assertEquals(5, NoteTemplate.forTags(NoteTags.ALL).size());
        assertEquals(2, NoteTemplate.forTags(NoteTags.STUDY).size());
        assertEquals(1, NoteTemplate.forTags(NoteTags.LIFE).size());
        assertEquals(1, NoteTemplate.forTags(NoteTags.IDEA).size());
        assertEquals(1, NoteTemplate.forTags(NoteTags.REFERENCE).size());
        assertEquals(0, NoteTemplate.forTags(0).size());
        assertEquals(0, NoteTemplate.forTags(NoteTags.WORK | NoteTags.MEETING
                | NoteTags.TODO | NoteTags.IMPORTANT).size());
        int checklists = 0;
        for (NoteTemplate template : NoteTemplate.forTags(NoteTags.ALL)) {
            String body = template.getBody(context);
            assertTrue(body.length() > 15);
            assertFalse(body.contains("Java"));
            assertFalse(body.contains("牛奶"));
            assertFalse(body.contains("HashMap"));
            assertFalse(body.contains("Android Studio"));
            if (template.isChecklist()) {
                checklists++;
                assertTrue(body.contains("□ "));
            }
        }
        assertEquals(2, checklists);
    }

    public void testTagOnlyUpdateAndRemovalPersist() {
        WorkingNote note = note("original");
        note.setTags(NoteTags.STUDY | NoteTags.IMPORTANT);
        assertTrue(note.saveNote());
        WorkingNote loaded = WorkingNote.load(context, note.getNoteId());
        assertEquals(NoteTags.STUDY | NoteTags.IMPORTANT, loaded.getTags());
        assertFalse(loaded.hasUnsavedChanges());
        loaded.setTags(NoteTags.LIFE | NoteTags.TODO);
        assertTrue(loaded.hasUnsavedChanges());
        assertTrue(loaded.saveNote());
        loaded = WorkingNote.load(context, note.getNoteId());
        assertEquals(NoteTags.LIFE | NoteTags.TODO, loaded.getTags());
        assertEquals("original", loaded.getContent());
        loaded.setTags(0);
        assertTrue(loaded.saveNote());
        assertEquals(0, WorkingNote.load(context, note.getNoteId()).getTags());
    }

    public void testBlankNoteWithTagsDoesNotCreateAnEmptyNote() {
        WorkingNote note = note(" ");
        note.setTags(NoteTags.STUDY);
        assertTrue(note.isBlankNewNote());
        assertFalse(note.saveNote());
        assertEquals(0L, note.getNoteId());
    }

    public void testNewNoteInheritsIncomingCategoryWithoutCreatingARow() throws Exception {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), NoteEditActivity.class);
        intent.setAction(Intent.ACTION_INSERT_OR_EDIT);
        intent.putExtra(Notes.INTENT_EXTRA_TAGS, NoteTags.STUDY | NoteTags.TODO);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity = (NoteEditActivity) getInstrumentation().startActivitySync(intent);
        onMain(() -> {
            assertEquals(NoteTags.STUDY | NoteTags.TODO, workingNote().getTags());
            assertTrue(workingNote().isBlankNewNote());
            assertEquals(0L, workingNote().getNoteId());
        });
    }

    public void testFailedFirstSaveRetainsTagsAndBodyForRetry() {
        WorkingNote note = note("body");
        note.setTags(NoteTags.LIFE | NoteTags.IMPORTANT);
        provider.failDataInsert = true;
        assertFalse(note.saveNote());
        assertEquals(0L, note.getNoteId());
        assertTrue(note.hasUnsavedChanges());
        provider.failDataInsert = false;
        assertTrue(note.saveNote());
        WorkingNote loaded = WorkingNote.load(context, note.getNoteId());
        assertEquals("body", loaded.getContent());
        assertEquals(NoteTags.LIFE | NoteTags.IMPORTANT, loaded.getTags());
    }

    public void testTagAndContentUpdateRollBackTogether() {
        WorkingNote note = note("before");
        note.setTags(NoteTags.WORK);
        assertTrue(note.saveNote());
        note.setTags(NoteTags.STUDY);
        note.setWorkingText("after");
        provider.failBatch = true;
        assertFalse(note.saveNote());
        WorkingNote loaded = WorkingNote.load(context, note.getNoteId());
        assertEquals("before", loaded.getContent());
        assertEquals(NoteTags.WORK, loaded.getTags());
        provider.failBatch = false;
        assertTrue(note.saveNote());
        assertEquals(NoteTags.STUDY, WorkingNote.load(context, note.getNoteId()).getTags());
    }

    public void testV4UpgradePreservesExistingRowsAndText() {
        WorkingNote note = note("migration original");
        assertTrue(note.saveNote());
        SQLiteDatabase database = helper.getWritableDatabase();
        // Reconstruct the actual v4 table definition without using DROP COLUMN (old Android).
        String create;
        try (Cursor c = database.rawQuery(
                "SELECT sql FROM sqlite_master WHERE type='table' AND name='note'", null)) {
            assertTrue(c.moveToFirst());
            create = c.getString(0);
        }
        ArrayList<String> triggers = new ArrayList<String>();
        try (Cursor c = database.rawQuery(
                "SELECT name FROM sqlite_master WHERE type='trigger'", null)) {
            while (c.moveToNext()) {
                triggers.add(c.getString(0));
            }
        }
        for (String trigger : triggers) {
            database.execSQL("DROP TRIGGER " + trigger);
        }
        database.execSQL("ALTER TABLE note RENAME TO note_v5_fixture");
        database.execSQL(create.replace(",tags INTEGER NOT NULL DEFAULT 0", ""));
        String columns;
        try (Cursor c = database.rawQuery("PRAGMA table_info(note)", null)) {
            StringBuilder names = new StringBuilder();
            while (c.moveToNext()) {
                if (names.length() > 0) {
                    names.append(',');
                }
                names.append(c.getString(1));
            }
            columns = names.toString();
        }
        database.execSQL("INSERT INTO note(" + columns + ") SELECT " + columns
                + " FROM note_v5_fixture");
        database.execSQL("DROP TABLE note_v5_fixture");
        database.setVersion(4);
        helper.close();
        helper = new NotesDatabaseHelper(context);
        setField(provider, "mHelper", helper, NotesProvider.class);
        assertEquals(9, helper.getWritableDatabase().getVersion());
        WorkingNote loaded = WorkingNote.load(context, note.getNoteId());
        assertEquals("migration original", loaded.getContent());
        assertEquals(0, loaded.getTags());
        loaded.setTags(NoteTags.STUDY);
        assertTrue(loaded.saveNote());
    }

    public void testAnyTagFilterSpansFoldersAndExcludesTrash() {
        WorkingNote study = note("study");
        study.setTags(NoteTags.STUDY | NoteTags.IMPORTANT);
        assertTrue(study.saveNote());
        long folder = insertFolder(Notes.ID_ROOT_FOLDER);
        WorkingNote nested = WorkingNote.createEmptyNote(context, folder,
                AppWidgetManager.INVALID_APPWIDGET_ID, Notes.TYPE_WIDGET_INVALIDE, 0);
        nested.setWorkingText("nested life");
        nested.setTags(NoteTags.LIFE);
        assertTrue(nested.saveNote());
        WorkingNote hidden = note("trashed");
        hidden.setTags(NoteTags.STUDY);
        assertTrue(hidden.saveNote());
        ContentValues moved = new ContentValues();
        moved.put(NoteColumns.PARENT_ID, Notes.ID_TRASH_FOLER);
        resolver.update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, hidden.getNoteId()),
                moved, null, null);
        long hiddenFolder = insertFolder(Notes.ID_TRASH_FOLER);
        WorkingNote hiddenChild = WorkingNote.createEmptyNote(context, hiddenFolder,
                AppWidgetManager.INVALID_APPWIDGET_ID, Notes.TYPE_WIDGET_INVALIDE, 0);
        hiddenChild.setWorkingText("hidden child");
        hiddenChild.setTags(NoteTags.STUDY);
        assertTrue(hiddenChild.saveNote());
        HashSet<Long> result = new HashSet<Long>();
        try (Cursor c = resolver.query(Notes.CONTENT_NOTE_URI, new String[] {NoteColumns.ID},
                NoteTags.filterSelection(), NoteTags.filterArguments(NoteTags.STUDY | NoteTags.LIFE),
                null)) {
            while (c.moveToNext()) {
                result.add(c.getLong(0));
            }
        }
        assertEquals(2, result.size());
        assertTrue(result.contains(study.getNoteId()));
        assertTrue(result.contains(nested.getNoteId()));
    }

    public void testEachNewNotePromptsEvenAfterPreviousPromptDismissed() throws Exception {
        openEditor(note(""), true);
        capture("first-template-prompt.png");
        assertTrue(preferences.getBoolean("template_prompt_seen", false));
        onMain(() -> {
            AlertDialog dialog = featureDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
            dialog.getListView().performItemClick(null, 0, 0);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        });
        onMain(() -> {
            assertEquals(0, workingNote().getTags());
            assertTrue(workingNote().isBlankNewNote());
        });
        closeEditor();
        openEditor(note(""), true);
        assertNotNull(featureDialog());
        assertTrue(featureDialog().isShowing());
    }

    public void testFirstPromptOffersOnlySelectedCategories() throws Exception {
        openEditor(note(""), true);
        onMain(() -> {
            AlertDialog first = featureDialog();
            first.getListView().performItemClick(null, 0, 0);
            first.getListView().performItemClick(null, 2, 2);
            first.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        onMain(() -> {
            AlertDialog choices = featureDialog();
            assertEquals(3, choices.getListView().getAdapter().getCount());
            choices.getListView().performItemClick(null, 0, 0);
            assertEquals(NoteTags.STUDY | NoteTags.LIFE, workingNote().getTags());
            assertTrue(workingNote().getContent().contains("【"));
        });
    }

    public void testExistingNoteOpensWithoutAutomaticPrompt() throws Exception {
        WorkingNote saved = note("existing note");
        saved.setTags(NoteTags.STUDY);
        assertTrue(saved.saveNote());
        Context target = getInstrumentation().getTargetContext();
        ContentProviderClient client = target.getContentResolver()
                .acquireContentProviderClient(Notes.CONTENT_NOTE_URI);
        assertNotNull(client);
        NotesProvider local = (NotesProvider) client.getLocalContentProvider();
        assertNotNull(local);
        // Route the real ACTION_VIEW path to the disposable database for this test only.
        Object originalHelper = getField(local, "mHelper", NotesProvider.class);
        setField(local, "mHelper", helper, NotesProvider.class);
        try {
            Intent intent = new Intent(target, NoteEditActivity.class);
            intent.setAction(Intent.ACTION_VIEW);
            intent.putExtra(Intent.EXTRA_UID, saved.getNoteId());
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity = (NoteEditActivity) getInstrumentation().startActivitySync(intent);
            onMain(() -> {
                assertNull(featureDialog());
                assertEquals(saved.getNoteId(), workingNote().getNoteId());
                assertEquals(NoteTags.STUDY, workingNote().getTags());
                assertEquals("existing note", workingNote().getContent());
            });
        } finally {
            closeEditor();
            setField(local, "mHelper", originalHelper, NotesProvider.class);
            client.release();
        }
    }

    public void testNewIntentStartsTagSelectionForAnotherNewNote() throws Exception {
        openEditor(note(""), true);
        onMain(() -> featureDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        onMain(() -> assertFalse(featureDialog().isShowing()));
        onMain(() -> {
            Intent intent = new Intent(activity, NoteEditActivity.class);
            intent.setAction(Intent.ACTION_INSERT_OR_EDIT);
            getInstrumentation().callActivityOnNewIntent(activity, intent);
            assertTrue(featureDialog().isShowing());
            assertTrue(workingNote().isBlankNewNote());
        });
    }

    public void testPendingNewNotePromptSurvivesRecreation() throws Exception {
        openEditor(note(""), true);
        Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(
                NoteEditActivity.class.getName(), null, false);
        try {
            onMain(() -> activity.recreate());
            NoteEditActivity recreated = (NoteEditActivity) monitor.waitForActivityWithTimeout(5000);
            assertNotNull(recreated);
            activity = recreated;
            getInstrumentation().waitForIdleSync();
            onMain(() -> {
                assertNotNull(featureDialog());
                assertTrue(featureDialog().isShowing());
                assertTrue(workingNote().isBlankNewNote());
            });
        } finally {
            getInstrumentation().removeMonitor(monitor);
        }
    }

    public void testFirstStepWithoutTagsSkipsTemplateDialog() throws Exception {
        openEditor(note(""), true);
        onMain(() -> {
            assertEquals(activity.getString(R.string.note_creation_next),
                    featureDialog().getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
            featureDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        onMain(() -> {
            assertFalse(featureDialog().isShowing());
            assertEquals(0, workingNote().getTags());
            assertTrue(workingNote().isBlankNewNote());
        });
    }

    public void testFirstStepWithNoMatchingTemplateSkipsSecondDialog() throws Exception {
        openEditor(note(""), true);
        onMain(() -> {
            featureDialog().getListView().performItemClick(null, 1, 1); // Work
            featureDialog().getListView().performItemClick(null, 7, 7); // Important
            featureDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        onMain(() -> {
            assertFalse(featureDialog().isShowing());
            assertEquals(NoteTags.WORK | NoteTags.IMPORTANT, workingNote().getTags());
            assertTrue(workingNote().isBlankNewNote());
        });
    }

    public void testSecondStepOffersBlankNoteAndKeepsSelectedTags() throws Exception {
        openEditor(note(""), true);
        onMain(() -> {
            featureDialog().getListView().performItemClick(null, 0, 0);
            featureDialog().getListView().performItemClick(null, 7, 7);
            featureDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        capture("template-choice.png");
        onMain(() -> {
            assertEquals(2, featureDialog().getListView().getAdapter().getCount());
            assertEquals(activity.getString(R.string.blank_note),
                    featureDialog().getButton(AlertDialog.BUTTON_NEGATIVE).getText().toString());
            featureDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        });
        onMain(() -> {
            assertFalse(featureDialog().isShowing());
            assertEquals(NoteTags.STUDY | NoteTags.IMPORTANT, workingNote().getTags());
            assertTrue(workingNote().isBlankNewNote());
            assertEquals(0L, workingNote().getNoteId());
        });
    }

    public void testEditorMenuAndNoTemplateCategoryPreserveText() throws Exception {
        WorkingNote note = note("keep me");
        note.setTags(NoteTags.WORK);
        openEditor(note);
        onMain(() -> {
            Menu menu = new PopupMenu(activity, activity.findViewById(R.id.more_options)).getMenu();
            activity.onPrepareOptionsMenu(menu);
            assertNotNull(menu.findItem(R.id.menu_note_tags));
            assertNotNull(menu.findItem(R.id.menu_use_template));
            activity.onOptionsItemSelected(menu.findItem(R.id.menu_use_template));
            assertNull(featureDialog());
            assertEquals("keep me", workingNote().getContent());
        });
    }

    public void testUntaggedNoteCanChooseTemplateCategory() throws Exception {
        openEditor(note(""));
        onMain(() -> {
            invoke(activity, "showTemplatesForCurrentTags");
            AlertDialog categories = featureDialog();
            assertEquals(8, categories.getListView().getAdapter().getCount());
            categories.getListView().performItemClick(null, 5, 5);
            assertEquals(1, featureDialog().getListView().getAdapter().getCount());
            featureDialog().getListView().performItemClick(null, 0, 0);
            assertEquals(NoteTags.IDEA, workingNote().getTags());
            assertEquals(NoteTemplate.forTags(NoteTags.IDEA).get(0).getBody(activity),
                    workingNote().getContent());
        });
    }

    public void testManageTagsCancelAndConfirm() throws Exception {
        WorkingNote note = note("body");
        note.setTags(NoteTags.STUDY);
        openEditor(note);
        onMain(() -> {
            invoke(activity, "showTagChooser", new Class<?>[] {boolean.class}, false);
            featureDialog().getListView().performItemClick(null, 2, 2);
            featureDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        });
        onMain(() -> {
            assertEquals(NoteTags.STUDY, note.getTags());
            invoke(activity, "showTagChooser", new Class<?>[] {boolean.class}, false);
            featureDialog().getListView().performItemClick(null, 2, 2);
            featureDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        onMain(() -> {
            assertEquals(NoteTags.STUDY | NoteTags.LIFE, note.getTags());
        });
    }

    public void testTemplateCancelDoesNotReplaceExistingContent() throws Exception {
        openEditor(note("keep me"));
        onMain(() -> {
            requestTemplate(NoteTemplate.forTags(NoteTags.IDEA).get(0));
            assertEquals("keep me", workingNote().getContent());
            featureDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            assertEquals("keep me", workingNote().getContent());
            assertEquals(0, workingNote().getTags());
        });
    }

    public void testTemplateAppendPreservesTextAndExistingTags() throws Exception {
        WorkingNote note = note("keep me");
        note.setTags(NoteTags.IMPORTANT);
        openEditor(note);
        NoteTemplate template = NoteTemplate.forTags(NoteTags.IDEA).get(0);
        onMain(() -> {
            requestTemplate(template);
            featureDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        onMain(() -> {
            assertEquals("keep me\n\n" + template.getBody(activity), note.getContent());
            assertEquals(NoteTags.IMPORTANT | NoteTags.IDEA, note.getTags());
        });
    }

    public void testReplacementRequiresSecondConfirmation() throws Exception {
        openEditor(note("keep me"));
        NoteTemplate template = NoteTemplate.forTags(NoteTags.IDEA).get(0);
        onMain(() -> {
            requestTemplate(template);
            featureDialog().getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        });
        onMain(() -> {
            assertEquals("keep me", workingNote().getContent());
            featureDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        });
        onMain(() -> {
            assertEquals("keep me", workingNote().getContent());
            requestTemplate(template);
            featureDialog().getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        });
        onMain(() -> {
            featureDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        onMain(() -> {
            assertEquals(template.getBody(activity), workingNote().getContent());
        });
    }

    public void testChecklistTemplateKeepsSectionsAndEmptyTasksAcrossSave() throws Exception {
        WorkingNote note = note("");
        openEditor(note);
        onMain(() -> {
            NoteTemplate template = NoteTemplate.forTags(NoteTags.LIFE).get(0);
            requestTemplate(template);
        });
        capture("shopping-template.png");
        onMain(() -> {
            assertEquals(TextNote.MODE_CHECK_LIST, note.getCheckListMode());
            LinearLayout list = (LinearLayout) activity.findViewById(R.id.note_edit_list);
            int tasks = 0;
            for (int i = 0; i < list.getChildCount(); i++) {
                View row = list.getChildAt(i);
                CheckBox checkbox = (CheckBox) row.findViewById(R.id.cb_edit_item);
                EditText text = (EditText) row.findViewById(R.id.et_edit_text);
                if (checkbox.getVisibility() == View.VISIBLE) {
                    tasks++;
                    if (tasks == 1) {
                        text.setText("test item");
                        checkbox.setChecked(true);
                    }
                }
                if (text.getText().toString().contains("【")) {
                    assertEquals(View.GONE, checkbox.getVisibility());
                }
            }
            assertEquals(4, tasks);
            assertEquals(Boolean.TRUE, invoke(activity, "saveNoteOrShowError"));
        });
        WorkingNote loaded = WorkingNote.load(context, note.getNoteId());
        assertEquals(NoteTags.LIFE, loaded.getTags());
        assertTrue(loaded.getContent().contains("√ test item"));
        assertEquals(3, occurrences(loaded.getContent(), "□ "));
        onMain(() -> {
            setField(activity, "mWorkingNote", loaded, NoteEditActivity.class);
            invoke(activity, "initNoteScreen");
            invoke(activity, "getWorkingText");
            assertEquals(loaded.getContent(), workingNote().getContent());
            assertFalse(loaded.hasUnsavedChanges());
        });
    }

    public void testTemplateAppendKeepsCheckedItemsAndPlainSections() throws Exception {
        WorkingNote note = note("√ finished\n□ pending\n");
        note.setCheckListMode(TextNote.MODE_CHECK_LIST);
        openEditor(note);
        onMain(() -> {
            requestTemplate(NoteTemplate.forTags(NoteTags.IDEA).get(0));
            featureDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        onMain(() -> {
            invoke(activity, "getWorkingText");
            assertTrue(note.getContent().startsWith("√ finished\n□ pending\n"));
            assertTrue(note.getContent().contains(NoteTemplate.forTags(NoteTags.IDEA)
                    .get(0).getBody(activity)));
            assertFalse(note.getContent().contains("□ 【"));
            assertEquals(TextNote.MODE_CHECK_LIST, note.getCheckListMode());
        });
    }

    public void testEmptyDraftStateRestorationDoesNotOpenIdZero() throws Exception {
        WorkingNote note = note("");
        note.setTags(NoteTags.STUDY | NoteTags.IMPORTANT);
        openEditor(note);
        Bundle state = new Bundle();
        onMain(() -> invoke(activity, "onSaveInstanceState", new Class<?>[] {Bundle.class}, state));
        assertEquals(0L, state.getLong(Intent.EXTRA_UID));
        assertEquals(NoteTags.STUDY | NoteTags.IMPORTANT, state.getInt("note_tags"));
        // Real recreation runs Android's save/restore lifecycle, including an unsaved draft.
        Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(
                NoteEditActivity.class.getName(), null, false);
        try {
            onMain(() -> activity.recreate());
            NoteEditActivity recreated = (NoteEditActivity) monitor.waitForActivityWithTimeout(5000);
            assertNotNull(recreated);
            activity = recreated;
            getInstrumentation().waitForIdleSync();
            onMain(() -> {
                assertEquals(NoteTags.STUDY | NoteTags.IMPORTANT, workingNote().getTags());
                assertTrue(workingNote().isBlankNewNote());
                assertEquals(0L, workingNote().getNoteId());
                assertNull(featureDialog());
            });
        } finally {
            getInstrumentation().removeMonitor(monitor);
        }
    }

    private long insertFolder(long parent) {
        ContentValues values = new ContentValues();
        values.put(NoteColumns.TYPE, Notes.TYPE_FOLDER);
        values.put(NoteColumns.PARENT_ID, parent);
        return ContentUris.parseId(resolver.insert(Notes.CONTENT_NOTE_URI, values));
    }

    public void testDiscardRestoresAllEditableFieldsAfterAutosave() {
        WorkingNote note = note("saved body");
        note.setTags(NoteTags.STUDY);
        note.setAlertDate(1000, false);
        note.convertToCallNote("10086", 2000);
        assertTrue(note.saveNote());
        note = WorkingNote.load(context, note.getNoteId());
        NoteEditSession checkpoint = note.beginEditSession();
        int originalColor = note.getBgColorId();
        long originalDataId;
        try (Cursor cursor = resolver.query(Notes.CONTENT_DATA_URI,
                new String[] { Notes.DataColumns.ID }, "note_id=? AND mime_type=?",
                new String[] { String.valueOf(note.getNoteId()), TextNote.CONTENT_ITEM_TYPE }, null)) {
            assertTrue(cursor.moveToFirst());
            originalDataId = cursor.getLong(0);
        }
        note.setWorkingText("draft body");
        note.setTags(NoteTags.LIFE | NoteTags.IMPORTANT);
        note.setBgColorId(originalColor == 0 ? 1 : 0);
        note.setCheckListMode(TextNote.MODE_CHECK_LIST);
        note.setAlertDate(3000, false);
        assertTrue(note.saveNote());
        assertFalse(note.hasUnsavedChanges());
        assertTrue(checkpoint.hasChanges(note));
        assertTrue(note.discardChanges(checkpoint));
        WorkingNote restored = WorkingNote.load(context, note.getNoteId());
        assertEquals("saved body", restored.getContent());
        assertEquals(NoteTags.STUDY, restored.getTags());
        assertEquals(originalColor, restored.getBgColorId());
        assertEquals(0, restored.getCheckListMode());
        assertEquals(1000L, restored.getAlertDate());
        assertFalse(checkpoint.hasChanges(restored));
        try (Cursor cursor = resolver.query(Notes.CONTENT_DATA_URI,
                new String[] { Notes.DataColumns.ID }, "note_id=?",
                new String[] { String.valueOf(note.getNoteId()) }, null)) {
            assertEquals(2, cursor.getCount()); // Original call data also survives.
        }
        try (Cursor cursor = resolver.query(ContentUris.withAppendedId(
                Notes.CONTENT_DATA_URI, originalDataId), null, null, null, null)) {
            assertEquals(1, cursor.getCount());
        }
    }

    public void testDiscardNewAutosavedNoteDeletesOnlyItsRows() {
        long folder = insertFolder(Notes.ID_ROOT_FOLDER);
        WorkingNote draft = WorkingNote.createEmptyNote(context, folder,
                AppWidgetManager.INVALID_APPWIDGET_ID, Notes.TYPE_WIDGET_INVALIDE, 0);
        NoteEditSession checkpoint = draft.beginEditSession();
        WorkingNote other = note("keep other note");
        assertTrue(other.saveNote());
        draft.setWorkingText("draft");
        draft.setTags(NoteTags.STUDY);
        assertTrue(draft.saveNote());
        long draftId = draft.getNoteId();
        assertTrue(draft.discardChanges(checkpoint));
        assertEquals(0, countNote(draftId));
        try (Cursor cursor = resolver.query(Notes.CONTENT_DATA_URI, null, "note_id=?",
                new String[] { String.valueOf(draftId) }, null)) {
            assertEquals(0, cursor.getCount());
        }
        try (Cursor cursor = resolver.query(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, folder),
                new String[] {NoteColumns.NOTES_COUNT}, null, null, null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals(0, cursor.getInt(0));
        }
        assertEquals("keep other note", WorkingNote.load(context, other.getNoteId()).getContent());
    }

    public void testCheckpointBundleRetainsLastExplicitSaveAcrossAutosaves() {
        WorkingNote note = note("first save");
        assertTrue(note.saveNote());
        NoteEditSession checkpoint = note.beginEditSession();
        note.setWorkingText("autosaved draft");
        assertTrue(note.saveNote());
        checkpoint = NoteEditSession.fromBundle(checkpoint.toBundle());
        assertTrue(checkpoint.hasChanges(note));
        assertTrue(note.discardChanges(checkpoint));
        assertEquals("first save", WorkingNote.load(context, note.getNoteId()).getContent());
    }

    public void testFailedRollbackIsAtomicAndCanRetry() {
        WorkingNote note = note("original");
        assertTrue(note.saveNote());
        NoteEditSession checkpoint = note.beginEditSession();
        note.setWorkingText("autosaved draft");
        assertTrue(note.saveNote());
        provider.failDataInsert = true;
        assertFalse(note.discardChanges(checkpoint));
        assertEquals("autosaved draft", WorkingNote.load(context, note.getNoteId()).getContent());
        provider.failDataInsert = false;
        assertTrue(note.discardChanges(checkpoint));
        assertEquals("original", WorkingNote.load(context, note.getNoteId()).getContent());
    }

    public void testDiscardDoesNotOverwriteSyncIdentity() {
        WorkingNote note = note("saved");
        assertTrue(note.saveNote());
        NoteEditSession checkpoint = note.beginEditSession();
        note.setWorkingText("draft");
        assertTrue(note.saveNote());
        ContentValues sync = new ContentValues();
        sync.put(NoteColumns.GTASK_ID, "latest-sync-id");
        resolver.update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, note.getNoteId()),
                sync, null, null);
        assertTrue(note.discardChanges(checkpoint));
        try (Cursor cursor = resolver.query(ContentUris.withAppendedId(
                Notes.CONTENT_NOTE_URI, note.getNoteId()), new String[] {NoteColumns.GTASK_ID},
                null, null, null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals("latest-sync-id", cursor.getString(0));
        }
    }

    public void testExitDialogDiscardsExistingAutosavedDraft() throws Exception {
        WorkingNote note = note("saved");
        note.setTags(NoteTags.STUDY);
        assertTrue(note.saveNote());
        openEditor(note);
        onMain(() -> {
            editorText().setText("autosaved draft");
            note.setTags(NoteTags.LIFE);
            getInstrumentation().callActivityOnPause(activity);
            getInstrumentation().callActivityOnResume(activity);
            invoke(activity, "requestExit");
        });
        capture("discard-exit-dialog.png");
        onMain(() -> {
            assertTrue(featureDialog().isShowing());
            assertEquals(activity.getString(R.string.note_discard_and_exit),
                    featureDialog().getButton(AlertDialog.BUTTON_NEGATIVE).getText().toString());
            featureDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        });
        assertTrue(activity.isFinishing());
        assertEquals("saved", WorkingNote.load(context, note.getNoteId()).getContent());
        assertEquals(NoteTags.STUDY, WorkingNote.load(context, note.getNoteId()).getTags());
    }

    public void testSaveButtonAdvancesCheckpointBeforeLaterDiscard() throws Exception {
        WorkingNote note = note("original");
        assertTrue(note.saveNote());
        openEditor(note);
        onMain(() -> {
            editorText().setText("explicitly saved");
            activity.findViewById(R.id.btn_save_note).performClick();
            editorText().setText("discard this part");
            getInstrumentation().callActivityOnPause(activity);
            getInstrumentation().callActivityOnResume(activity);
            invoke(activity, "requestExit");
        });
        onMain(() -> featureDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
        assertTrue(activity.isFinishing());
        assertEquals("explicitly saved", WorkingNote.load(context, note.getNoteId()).getContent());
    }

    public void testNewTemplateAutosavedThenDiscardedLeavesNoNote() throws Exception {
        WorkingNote note = note("");
        openEditor(note);
        onMain(() -> {
            requestTemplate(NoteTemplate.forTags(NoteTags.STUDY).get(0));
            getInstrumentation().callActivityOnPause(activity);
            getInstrumentation().callActivityOnResume(activity);
            assertTrue(note.existInDatabase());
            invoke(activity, "requestExit");
        });
        long draftId = note.getNoteId();
        onMain(() -> featureDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
        assertTrue(activity.isFinishing());
        assertEquals(0, countNote(draftId));
    }

    public void testNewNoteDiscardWithoutAutosaveDoesNotSaveOnPause() throws Exception {
        WorkingNote note = note("new draft");
        openEditor(note);
        onMain(() -> invoke(activity, "requestExit"));
        onMain(() -> featureDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
        assertTrue(activity.isFinishing());
        assertEquals(0L, note.getNoteId());
    }

    public void testNewNoteExplicitlySavedIsKeptOnLaterDiscard() throws Exception {
        WorkingNote note = note("keep saved new note");
        openEditor(note);
        onMain(() -> {
            activity.findViewById(R.id.btn_save_note).performClick();
            editorText().setText("discarded edit");
            invoke(activity, "requestExit");
        });
        onMain(() -> featureDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
        assertEquals("keep saved new note", WorkingNote.load(context, note.getNoteId()).getContent());
    }

    public void testSaveAndExitCommitsAndClosesEditor() throws Exception {
        WorkingNote note = note("save on exit");
        openEditor(note);
        onMain(() -> invoke(activity, "requestExit"));
        onMain(() -> featureDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        assertTrue(activity.isFinishing());
        assertEquals("save on exit", WorkingNote.load(context, note.getNoteId()).getContent());
    }

    public void testFailedSaveAndExitKeepsEditorOpen() throws Exception {
        WorkingNote note = note("keep draft on failure");
        openEditor(note);
        provider.failBatch = true;
        onMain(() -> invoke(activity, "requestExit"));
        onMain(() -> featureDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        assertFalse(activity.isFinishing());
        assertEquals("keep draft on failure", editorText().getText().toString());
        assertTrue(note.hasUnsavedChanges());
    }

    public void testFailedDiscardKeepsEditorAndCanRetry() throws Exception {
        WorkingNote note = note("original");
        assertTrue(note.saveNote());
        openEditor(note);
        onMain(() -> {
            editorText().setText("autosaved draft");
            getInstrumentation().callActivityOnPause(activity);
            getInstrumentation().callActivityOnResume(activity);
            invoke(activity, "requestExit");
        });
        provider.failDataInsert = true;
        onMain(() -> featureDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
        assertFalse(activity.isFinishing());
        assertEquals("autosaved draft", WorkingNote.load(context, note.getNoteId()).getContent());
        assertEquals(Boolean.FALSE, getField(activity, "mDiscardedOnExit", NoteEditActivity.class));
        provider.failDataInsert = false;
        onMain(() -> invoke(activity, "requestExit"));
        onMain(() -> featureDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
        assertTrue(activity.isFinishing());
        assertEquals("original", WorkingNote.load(context, note.getNoteId()).getContent());
    }

    private EditText editorText() {
        return (EditText) activity.findViewById(R.id.note_edit_view);
    }

    public void testTitleOnlyNoteSavesAndTitleEditsPreserveBody() {
        WorkingNote note = note("");
        note.setTitle("Independent title");
        assertFalse(note.isBlankNewNote());
        assertTrue(note.saveNote());
        WorkingNote loaded = WorkingNote.load(context, note.getNoteId());
        assertEquals("Independent title", loaded.getTitle());
        assertEquals("", loaded.getContent());
        assertEquals("Independent title", net.micode.notes.tool.DataUtils.getSnippetById(
                resolver, note.getNoteId()));
        loaded.setWorkingText("body unchanged");
        assertTrue(loaded.saveNote());
        loaded.setTitle("New title");
        assertTrue(loaded.hasUnsavedChanges());
        assertTrue(loaded.saveNote());
        loaded = WorkingNote.load(context, note.getNoteId());
        assertEquals("New title", loaded.getTitle());
        assertEquals("body unchanged", loaded.getContent());
    }

    public void testTitleFailureRetryAndCheckpointRestore() {
        WorkingNote note = note("body");
        note.setTitle("Saved title");
        assertTrue(note.saveNote());
        NoteEditSession checkpoint = note.beginEditSession();
        note.setTitle("Changed title");
        provider.failBatch = true;
        assertFalse(note.saveNote());
        assertTrue(note.hasUnsavedChanges());
        assertEquals("Saved title", WorkingNote.load(context, note.getNoteId()).getTitle());
        provider.failBatch = false;
        assertTrue(note.saveNote());
        assertTrue(checkpoint.hasChanges(note));
        assertTrue(note.discardChanges(NoteEditSession.fromBundle(checkpoint.toBundle())));
        assertEquals("Saved title", WorkingNote.load(context, note.getNoteId()).getTitle());
    }

    public void testTitleSearchAndRecycleRestorePreserveIndependentBody() {
        WorkingNote note = note("body text");
        note.setTitle("Special %_ title");
        assertTrue(note.saveNote());
        android.net.Uri search = android.net.Uri.parse("content://" + Notes.AUTHORITY + "/search")
                .buildUpon().appendQueryParameter("pattern", "Special %_").build();
        try (Cursor cursor = resolver.query(search, null, null, null, null)) {
            assertEquals(1, cursor.getCount());
            assertTrue(cursor.moveToFirst());
            assertEquals("Special %_ title", cursor.getString(cursor.getColumnIndexOrThrow(
                    android.app.SearchManager.SUGGEST_COLUMN_TEXT_1)));
        }
        assertTrue(net.micode.notes.model.RecycleBin.trash(resolver,
                new HashSet<Long>(java.util.Collections.singleton(note.getNoteId()))).success);
        assertEquals("Special %_ title", net.micode.notes.model.RecycleBin.list(resolver).get(0).title);
        assertTrue(net.micode.notes.model.RecycleBin.restore(resolver,
                new HashSet<Long>(java.util.Collections.singleton(note.getNoteId()))).success);
        WorkingNote restored = WorkingNote.load(context, note.getNoteId());
        assertEquals("Special %_ title", restored.getTitle());
        assertEquals("body text", restored.getContent());
    }

    public void testEditorShowsLabelsOnlyInHeaderAndLargerIndependentTitle() throws Exception {
        WorkingNote note = note("body");
        openEditor(note);
        onMain(() -> {
            android.widget.TextView tags = (android.widget.TextView) activity.findViewById(R.id.note_tags);
            assertEquals(View.GONE, tags.getVisibility());
            assertFalse(tags.isClickable());
            assertSame(activity.findViewById(R.id.note_title), tags.getParent());
            EditText title = (EditText) activity.findViewById(R.id.note_title_input);
            assertTrue(title.getTextSize() > editorText().getTextSize());
            assertEquals(title.getPaddingBottom(), editorText().getPaddingTop());
            android.widget.TextView date = (android.widget.TextView) activity.findViewById(R.id.tv_modified_date);
            assertEquals(date.getTextSize(), tags.getTextSize(), 0.01f);
            assertEquals(date.getCurrentTextColor(), tags.getCurrentTextColor());
            note.setTags(NoteTags.STUDY | NoteTags.IMPORTANT);
            invoke(activity, "initNoteScreen");
            assertEquals(View.VISIBLE, tags.getVisibility());
            assertEquals(NoteTags.display(activity, note.getTags()), tags.getText().toString());
            title.setText("User title");
            activity.findViewById(R.id.btn_save_note).performClick();
        });
        WorkingNote loaded = WorkingNote.load(context, note.getNoteId());
        assertEquals("User title", loaded.getTitle());
        assertEquals("body", loaded.getContent());
        capture("independent-title-editor.png");
    }

    public void testDisplayTitleHandlesSentencesBlankLinesAndChecklistMarkers() {
        assertEquals("手动标题", NotePreview.title(" 手动标题 ", "正文第一句。第二句。"));
        assertEquals("第一句话。", NotePreview.title("", "\n  □ 第一句话。第二句话。\n后续内容"));
        assertEquals("购物清单", NotePreview.title(" ", "\r\n√ 购物清单\n食品"));
        assertEquals("First sentence!", NotePreview.title(null, "First sentence! Second sentence."));
        assertEquals("价格为 3.14 元。", NotePreview.title("", "价格为 3.14 元。下一句"));
        assertEquals("", NotePreview.title(null, null));
        assertEquals("", NotePreview.title("", "\n□\n  "));
    }

    public void testHomeTitleFallbackDoesNotRewriteSavedContent() {
        String body = "第一句话。第二句话。\n后续内容";
        WorkingNote note = note(body);
        assertTrue(note.saveNote());
        String[] projection = (String[]) getField(null, "PROJECTION", NoteItemData.class);
        try (Cursor cursor = resolver.query(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI,
                note.getNoteId()), projection, null, null, null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals("第一句话。", new NoteItemData(context, cursor).getSnippet());
        }
        note.setTitle("独立标题");
        assertTrue(note.saveNote());
        try (Cursor cursor = resolver.query(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI,
                note.getNoteId()), projection, null, null, null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals("独立标题", new NoteItemData(context, cursor).getSnippet());
        }
        assertEquals(body, WorkingNote.load(context, note.getNoteId()).getContent());
    }

    public void testEditorDiscardRollsBackAutosavedTitle() throws Exception {
        WorkingNote note = note("saved body");
        note.setTitle("Saved title");
        assertTrue(note.saveNote());
        openEditor(note);
        onMain(() -> {
            ((EditText) activity.findViewById(R.id.note_title_input)).setText("Discarded title");
            getInstrumentation().callActivityOnPause(activity);
            getInstrumentation().callActivityOnResume(activity);
            invoke(activity, "requestExit");
        });
        onMain(() -> featureDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
        assertTrue(activity.isFinishing());
        assertEquals("Saved title", WorkingNote.load(context, note.getNoteId()).getTitle());
    }

    public void testTitleOnlyDraftCanBeDiscardedWithoutCreatingNote() throws Exception {
        WorkingNote note = note("");
        openEditor(note);
        onMain(() -> {
            ((EditText) activity.findViewById(R.id.note_title_input)).setText("Unsaved title");
            invoke(activity, "requestExit");
        });
        onMain(() -> featureDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
        assertTrue(activity.isFinishing());
        assertEquals(0L, note.getNoteId());
    }

    public void testV6UpgradeAddsEmptyTitleWithoutChangingBodyOrTags() {
        WorkingNote note = note("original body");
        note.setTags(NoteTags.STUDY);
        assertTrue(note.saveNote());
        SQLiteDatabase db = helper.getWritableDatabase();
        String sql;
        try (Cursor c = db.rawQuery("SELECT sql FROM sqlite_master WHERE name='note'", null)) {
            assertTrue(c.moveToFirst()); sql = c.getString(0);
        }
        ArrayList<String> triggers = new ArrayList<String>();
        try (Cursor c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='trigger'", null)) {
            while (c.moveToNext()) { triggers.add(c.getString(0)); }
        }
        for (String trigger : triggers) { db.execSQL("DROP TRIGGER " + trigger); }
        db.execSQL("ALTER TABLE note RENAME TO note_title_fixture");
        db.execSQL(sql.replace(",pinned INTEGER NOT NULL DEFAULT 0", "").replace(",title TEXT NOT NULL DEFAULT ''", ""));
        StringBuilder columns = new StringBuilder();
        try (Cursor c = db.rawQuery("PRAGMA table_info(note)", null)) {
            while (c.moveToNext()) {
                if (columns.length() > 0) { columns.append(','); }
                columns.append(c.getString(1));
            }
        }
        db.execSQL("INSERT INTO note(" + columns + ") SELECT " + columns + " FROM note_title_fixture");
        db.execSQL("DROP TABLE note_title_fixture");
        db.setVersion(6); helper.close();
        helper = new NotesDatabaseHelper(context);
        setField(provider, "mHelper", helper, NotesProvider.class);
        assertEquals(9, helper.getWritableDatabase().getVersion());
        WorkingNote restored = WorkingNote.load(context, note.getNoteId());
        assertEquals("", restored.getTitle());
        assertEquals("original body", restored.getContent());
        assertEquals(NoteTags.STUDY, restored.getTags());
    }

    private int countNote(long id) {
        try (Cursor cursor = resolver.query(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id),
                new String[] {NoteColumns.ID}, null, null, null)) {
            return cursor.getCount();
        }
    }

    private void capture(String name) throws Exception {
        if (android.os.Build.VERSION.SDK_INT >= 18) {
            // Screenshots are visual artifacts; allow the activity transition to finish.
            android.os.SystemClock.sleep(500);
            Bitmap bitmap = getInstrumentation().getUiAutomation().takeScreenshot();
            assertNotNull(bitmap);
            File file = new File(getInstrumentation().getTargetContext().getCacheDir(), name);
            try (FileOutputStream stream = new FileOutputStream(file)) {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream));
            } finally {
                bitmap.recycle();
            }
        }
    }

    private WorkingNote note(String text) {
        WorkingNote note = WorkingNote.createEmptyNote(context, Notes.ID_ROOT_FOLDER,
                AppWidgetManager.INVALID_APPWIDGET_ID, Notes.TYPE_WIDGET_INVALIDE, 0);
        note.setWorkingText(text);
        return note;
    }

    private void openEditor(WorkingNote note) throws Exception {
        openEditor(note, false);
    }

    private void openEditor(WorkingNote note, boolean keepCreationPrompt) throws Exception {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), NoteEditActivity.class);
        intent.setAction(Intent.ACTION_INSERT_OR_EDIT);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity = (NoteEditActivity) getInstrumentation().startActivitySync(intent);
        if (!keepCreationPrompt) {
            onMain(() -> {
                if (featureDialog() != null && featureDialog().isShowing()) {
                    featureDialog().cancel();
                }
                setField(activity, "mFeatureDialog", null, NoteEditActivity.class);
            });
        }
        onMain(() -> {
            setField(activity, "mWorkingNote", note, NoteEditActivity.class);
            setField(activity, "mEditSession", note.beginEditSession(), NoteEditActivity.class);
            invoke(activity, "initNoteScreen");
        });
    }

    private void closeEditor() {
        if (activity != null) {
            onMain(() -> activity.finish());
            activity = null;
        }
    }

    private WorkingNote workingNote() {
        return (WorkingNote) getField(activity, "mWorkingNote", NoteEditActivity.class);
    }

    private AlertDialog featureDialog() {
        return (AlertDialog) getField(activity, "mFeatureDialog", NoteEditActivity.class);
    }

    private void requestTemplate(NoteTemplate template) {
        invoke(activity, "requestTemplate", new Class<?>[] {NoteTemplate.class}, template);
    }

    private void onMain(Runnable action) {
        final Throwable[] failure = new Throwable[1];
        getInstrumentation().runOnMainSync(() -> {
            try {
                action.run();
            } catch (Throwable error) {
                failure[0] = error;
            }
        });
        getInstrumentation().waitForIdleSync();
        if (failure[0] != null) {
            throw new AssertionError(failure[0]);
        }
    }

    private static int occurrences(String text, String token) {
        return (text.length() - text.replace(token, "").length()) / token.length();
    }

    private static Object getField(Object object, String name, Class<?> owner) {
        try {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(object);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void setField(Object object, String name, Object value, Class<?> owner) {
        try {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            field.set(object, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static Object invoke(Object object, String name) {
        return invoke(object, name, new Class<?>[0]);
    }

    private static Object invoke(Object object, String name, Class<?>[] parameters, Object... args) {
        try {
            Method method = NoteEditActivity.class.getDeclaredMethod(name, parameters);
            method.setAccessible(true);
            return method.invoke(object, args);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private class TestProvider extends NotesProvider {
        boolean failBatch;
        boolean failDataInsert;

        @Override public boolean onCreate() {
            setField(this, "mHelper", helper, NotesProvider.class);
            return true;
        }

        @Override public android.net.Uri insert(android.net.Uri uri, ContentValues values) {
            android.net.Uri result = super.insert(uri, values);
            if (failDataInsert && uri.equals(Notes.CONTENT_DATA_URI)) {
                throw new SQLiteException("Injected insert failure");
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
