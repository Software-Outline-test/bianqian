package net.micode.notes;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Instrumentation;
import android.appwidget.AppWidgetManager;
import android.content.ContentProviderClient;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.SystemClock;
import android.preference.PreferenceManager;
import android.test.InstrumentationTestCase;
import android.test.RenamingDelegatingContext;
import android.test.mock.MockContentResolver;
import android.widget.EditText;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.NotesDatabaseHelper;
import net.micode.notes.data.NotesProvider;
import net.micode.notes.model.NoteTags;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.ocr.OcrController;
import net.micode.notes.ocr.OcrDraft;
import net.micode.notes.ocr.OcrImageLoader;
import net.micode.notes.ui.NoteEditActivity;
import net.micode.notes.ui.NotesListActivity;
import net.micode.notes.ui.OcrImportActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;

/** Real bundled OCR and full editor integration against a disposable SQLite database. */
public class OcrImportTest extends InstrumentationTestCase {
    private Context target, context;
    private Context images;
    private NotesDatabaseHelper helper;
    private NotesProvider provider;
    private Object originalHelper;
    private ContentProviderClient client;
    private OcrImportActivity activity;
    private NoteEditActivity editor;
    private NotesListActivity home;
    private SharedPreferences preferences;
    private boolean hadIntroduction, originalIntroduction;

    @Override protected void setUp() throws Exception {
        super.setUp();
        target = getInstrumentation().getTargetContext();
        MockContentResolver imageResolver = new MockContentResolver(target);
        images = new ContextWrapper(target) {
            @Override public ContentResolver getContentResolver() { return imageResolver; }
        };
        OcrTestProvider fixtures = new OcrTestProvider();
        ProviderInfo info = new ProviderInfo();
        info.authority = "net.micode.notes.test.ocr";
        fixtures.attachInfo(images, info);
        imageResolver.addProvider(info.authority, fixtures);
        Context database = new RenamingDelegatingContext(target, "ocr_test_" + System.nanoTime() + "_");
        context = new ContextWrapper(database) {
            @Override public ContentResolver getContentResolver() { return target.getContentResolver(); }
        };
        helper = new NotesDatabaseHelper(context);
        helper.getWritableDatabase();
        client = target.getContentResolver().acquireContentProviderClient(Notes.CONTENT_NOTE_URI);
        provider = (NotesProvider) client.getLocalContentProvider();
        originalHelper = get(provider, NotesProvider.class, "mHelper");
        set(provider, NotesProvider.class, "mHelper", helper);
        preferences = PreferenceManager.getDefaultSharedPreferences(target);
        String key = "net.micode.notes.introduction";
        hadIntroduction = preferences.contains(key);
        originalIntroduction = preferences.getBoolean(key, false);
        preferences.edit().putBoolean(key, true).commit();
    }

    @Override protected void tearDown() throws Exception {
        try {
            onMain(() -> {
                if (editor != null) { editor.finish(); }
                if (activity != null) { activity.finish(); }
                if (home != null) { home.finish(); }
            });
            if (provider != null) {
                set(provider, NotesProvider.class, "mHelper", originalHelper);
                client.release();
            }
            String file = new File(helper.getWritableDatabase().getPath()).getName();
            helper.close();
            target.deleteDatabase(file);
            SharedPreferences.Editor edit = preferences.edit();
            if (hadIntroduction) { edit.putBoolean("net.micode.notes.introduction", originalIntroduction); }
            else { edit.remove("net.micode.notes.introduction"); }
            edit.commit();
        } finally { super.tearDown(); }
    }

    public void testSamplingBoundsLargeAndNormalImages() throws Exception {
        assertEquals(1, OcrImageLoader.sampleSize(1080, 1920));
        assertEquals(8, OcrImageLoader.sampleSize(20000, 10000));
        assertEquals(8, OcrImageLoader.sampleSize(12000, 12000));
        try { OcrImageLoader.sampleSize(0, 100); fail("Invalid dimensions accepted"); }
        catch (IOException expected) { }
        OcrImageLoader.Image image = OcrImageLoader.importImage(images, OcrTestProvider.image("large.png"));
        try {
            assertTrue(image.bitmap.getWidth() <= OcrImageLoader.MAX_EDGE);
            assertTrue((long) image.bitmap.getWidth() * image.bitmap.getHeight() <= OcrImageLoader.MAX_PIXELS);
        } finally { image.bitmap.recycle(); image.file.delete(); }
    }

    public void testAllEightExifOrientationsAndJpegMetadata() throws Exception {
        Bitmap source = Bitmap.createBitmap(new int[] {Color.RED, Color.GREEN, Color.BLUE,
                Color.YELLOW, Color.MAGENTA, Color.CYAN}, 2, 3, Bitmap.Config.ARGB_8888);
        int[] corners = {Color.RED, Color.GREEN, Color.CYAN, Color.MAGENTA,
                Color.RED, Color.MAGENTA, Color.CYAN, Color.GREEN};
        try {
            for (int orientation = 1; orientation <= 8; orientation++) {
                Bitmap upright = OcrImageLoader.orient(source, orientation);
                assertEquals(corners[orientation - 1], upright.getPixel(0, 0));
                assertEquals(orientation >= 5 ? 3 : 2, upright.getWidth());
                if (upright != source) { upright.recycle(); }
            }
        } finally { source.recycle(); }
        OcrImageLoader.Image image = OcrImageLoader.importImage(images, OcrTestProvider.image("rotated.jpg"));
        try { assertEquals(800, image.bitmap.getWidth()); assertEquals(1400, image.bitmap.getHeight()); }
        finally { image.bitmap.recycle(); image.file.delete(); }
    }

    public void testOversizeImageFailsWithoutLeavingNewCacheFile() throws Exception {
        File directory = new File(target.getCacheDir(), "ocr_images");
        directory.mkdirs();
        String[] before = directory.list();
        try {
            OcrImageLoader.importImage(images, OcrTestProvider.image("oversize.bin"));
            fail("Oversize image accepted");
        } catch (IOException expected) { }
        String[] after = directory.list();
        Arrays.sort(before); Arrays.sort(after);
        assertTrue(Arrays.equals(before, after));
    }

    public void testRestoredImageCannotReadOutsideOwnedCache() throws Exception {
        File unrelated = File.createTempFile("ocr-", ".img", target.getCacheDir());
        try { assertNull(OcrImageLoader.restoredCacheFile(target, unrelated.getPath())); }
        finally { unrelated.delete(); }
        OcrImageLoader.Image image = OcrImageLoader.importImage(images, OcrTestProvider.image("blank.png"));
        try { assertEquals(image.file.getCanonicalFile(), OcrImageLoader.restoredCacheFile(target, image.file.getPath())); }
        finally { image.bitmap.recycle(); image.file.delete(); }
    }

    public void testBundledChineseEnglishAndNumbersRecognized() throws Exception {
        open(); load("chinese.png");
        onMain(() -> activity.findViewById(R.id.ocr_recognize).performClick());
        waitIdleController();
        onMain(() -> {
            String result = body().getText().toString();
            // OCR is probabilistic; verify representative Chinese phrases, Latin text and digits.
            assertTrue(result, result.contains("软件工程"));
            assertTrue(result, result.contains("学习计划"));
            assertTrue(result, result.contains("2026"));
            assertTrue(result, result.contains("Android"));
            assertTrue(activity.findViewById(R.id.ocr_create).isEnabled());
        });
        capture("ocr-recognized.png");
        assertEquals(0, countNotes());
    }

    public void testCorruptImageKeepsReviewedTextAndAllowsRetry() throws Exception {
        open();
        onMain(() -> body().setText("already reviewed"));
        load("corrupt.bin");
        onMain(() -> {
            assertEquals(R.string.ocr_image_error, controller().getStatus());
            assertEquals("already reviewed", body().getText().toString());
            assertTrue(activity.findViewById(R.id.ocr_choose).isEnabled());
        });
        load("chinese.png");
        onMain(() -> {
            assertNotNull(controller().getImage());
            assertEquals("", body().getText().toString());
        });
    }

    public void testEmptyRecognitionDoesNotDestroyReviewedText() throws Exception {
        open(); load("blank.png");
        onMain(() -> {
            body().setText("keep this correction");
            activity.findViewById(R.id.ocr_recognize).performClick();
        });
        onMain(() -> dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        waitIdleController();
        onMain(() -> {
            assertEquals(R.string.ocr_no_text, controller().getStatus());
            assertEquals("keep this correction", body().getText().toString());
        });
    }

    public void testCancelledPickerKeepsReviewedText() throws Exception {
        open();
        IntentFilter filter = new IntentFilter(Intent.ACTION_OPEN_DOCUMENT);
        filter.addCategory(Intent.CATEGORY_OPENABLE);
        filter.addDataType("image/*");
        Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(filter,
                new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true);
        try {
            onMain(() -> {
                body().setText("keep after picker cancellation");
                activity.findViewById(R.id.ocr_choose).performClick();
            });
            onMain(() -> dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick());
            assertEquals(1, monitor.getHits());
            onMain(() -> assertEquals("keep after picker cancellation", body().getText().toString()));
            assertEquals(0, countNotes());
        } finally {
            if (monitor.getHits() == 0) {
                getInstrumentation().getUiAutomation().performGlobalAction(
                        android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
            }
            getInstrumentation().removeMonitor(monitor);
        }
    }

    public void testRecreationKeepsImageAndUserCorrections() throws Exception {
        open(); load("chinese.png");
        OcrController original = controller();
        onMain(() -> { title().setText("自定标题"); body().setText("校对后的正文"); });
        Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(
                OcrImportActivity.class.getName(), null, false);
        try {
            onMain(() -> activity.recreate());
            Activity recreated = getInstrumentation().waitForMonitorWithTimeout(monitor, 5000);
            assertNotNull(recreated); activity = (OcrImportActivity) recreated;
            onMain(() -> {
                assertSame(original, controller());
                assertFalse(controller().getImage().isRecycled());
                assertEquals("校对后的正文", body().getText().toString());
                assertEquals("自定标题", title().getText().toString());
            });
            capture("ocr-review.png");
        } finally { getInstrumentation().removeMonitor(monitor); }
    }

    public void testReviewedDraftOnlyPersistsAfterEditorSaves() throws Exception {
        WorkingNote existing = WorkingNote.createEmptyNote(context, 0,
                AppWidgetManager.INVALID_APPWIDGET_ID, Notes.TYPE_WIDGET_INVALIDE, 0);
        existing.setWorkingText("unrelated original note"); assertTrue(existing.saveNote());
        open();
        onMain(() -> { title().setText("课程笔记"); body().setText("校对后的内容。\n保留换行。"); });
        openGeneratedEditor();
        assertEquals(1, countNotes());
        onMain(() -> {
            assertEquals("课程笔记", workingNote().getTitle());
            assertEquals("校对后的内容。\n保留换行。", workingNote().getContent());
            assertEquals(NoteTags.STUDY, workingNote().getTags());
            assertEquals(0L, workingNote().getNoteId());
            assertNull(get(editor, NoteEditActivity.class, "mFeatureDialog"));
            editor.findViewById(R.id.btn_save_note).performClick();
        });
        assertEquals(2, countNotes());
        assertEquals("unrelated original note", WorkingNote.load(context, existing.getNoteId()).getContent());
        assertEquals("课程笔记", WorkingNote.load(context, workingNote().getNoteId()).getTitle());
    }

    public void testDirectExitRemovesAutosavedImportedDraft() throws Exception {
        open();
        onMain(() -> body().setText("unsaved OCR draft"));
        openGeneratedEditor();
        onMain(() -> {
            getInstrumentation().callActivityOnPause(editor);
            getInstrumentation().callActivityOnResume(editor);
            assertTrue(workingNote().getNoteId() > 0);
            editor.findViewById(R.id.btn_exit_note).performClick();
        });
        onMain(() -> ((AlertDialog) get(editor, NoteEditActivity.class, "mFeatureDialog"))
                .getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
        assertTrue(editor.isFinishing());
        assertEquals(0, countNotes());
    }

    public void testEmptyReviewCannotCreateNoteAndDiscardNeedsConfirmation() throws Exception {
        open();
        onMain(() -> {
            assertFalse(activity.findViewById(R.id.ocr_create).isEnabled());
            body().setText("pending text");
            activity.onBackPressed();
        });
        onMain(() -> dialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
        assertFalse(activity.isFinishing());
        onMain(() -> activity.onBackPressed());
        onMain(() -> dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        assertTrue(activity.isFinishing());
        assertEquals(0, countNotes());
    }

    public void testDraftRejectsEmptyOrOversizedText() {
        char[] oversized = new char[OcrDraft.MAX_TEXT_LENGTH + 1];
        Arrays.fill(oversized, 'x');
        for (String value : new String[] {"", "   ", null, new String(oversized)}) {
            try { OcrDraft.editorIntent(target, 0, 0, "", value); fail("Invalid draft accepted"); }
            catch (IllegalArgumentException expected) { }
        }
    }

    public void testFinishingDuringRecognitionReleasesBitmapAfterTask() throws Exception {
        open(); load("chinese.png");
        OcrController session = controller();
        Bitmap image = session.getImage();
        onMain(() -> { session.recognize(); activity.finish(); });
        long end = SystemClock.uptimeMillis() + 30000;
        boolean[] released = new boolean[1];
        while (SystemClock.uptimeMillis() < end) {
            onMain(() -> released[0] = image.isRecycled());
            if (released[0]) { break; }
            SystemClock.sleep(50);
        }
        assertTrue(released[0]);
        assertEquals(0, countNotes());
    }

    public void testMissingOriginalFolderFallsBackToHome() throws Exception {
        open();
        onMain(() -> {
            activity.getIntent().putExtra(Notes.INTENT_EXTRA_FOLDER_ID, 99887766L);
            body().setText("reviewed import");
        });
        openGeneratedEditor();
        onMain(() -> editor.findViewById(R.id.btn_save_note).performClick());
        try (Cursor cursor = target.getContentResolver().query(ContentUris.withAppendedId(
                Notes.CONTENT_NOTE_URI, workingNote().getNoteId()), new String[] {NoteColumns.PARENT_ID}, null, null, null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals(Notes.ID_ROOT_FOLDER, cursor.getLong(0));
        }
    }

    public void testHomeMenuOpensImageImport() throws Exception {
        home = (NotesListActivity) getInstrumentation().startActivitySync(new Intent(target,
                NotesListActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(
                OcrImportActivity.class.getName(), null, false);
        try {
            assertTrue(getInstrumentation().invokeMenuActionSync(home, R.id.menu_ocr_import, 0));
            Activity opened = getInstrumentation().waitForMonitorWithTimeout(monitor, 5000);
            assertNotNull(opened); activity = (OcrImportActivity) opened;
            assertEquals(0, countNotes());
            capture("ocr-empty.png");
        } finally { getInstrumentation().removeMonitor(monitor); }
    }

    private void open() {
        activity = (OcrImportActivity) getInstrumentation().startActivitySync(new Intent(target,
                OcrImportActivity.class).putExtra(Notes.INTENT_EXTRA_TAGS, NoteTags.STUDY)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        onMain(() -> set(controller(), OcrController.class, "mContext", images));
    }
    private void load(String name) {
        deliverResult(Activity.RESULT_OK, new Intent().setData(OcrTestProvider.image(name)));
        waitIdleController();
    }
    private void deliverResult(int result, Intent data) {
        onMain(() -> {
            try {
                Method method = OcrImportActivity.class.getDeclaredMethod("onActivityResult", int.class, int.class, Intent.class);
                method.setAccessible(true);
                method.invoke(activity, 1, result, data);
            } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
        });
    }
    private void waitIdleController() {
        long end = SystemClock.uptimeMillis() + 45000;
        boolean[] ready = new boolean[1];
        while (SystemClock.uptimeMillis() < end) {
            onMain(() -> ready[0] = !controller().isBusy());
            if (ready[0]) { return; }
            SystemClock.sleep(50);
        }
        fail("OCR did not complete");
    }
    private void openGeneratedEditor() {
        Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(NoteEditActivity.class.getName(), null, false);
        try {
            onMain(() -> activity.findViewById(R.id.ocr_create).performClick());
            Activity opened = getInstrumentation().waitForMonitorWithTimeout(monitor, 5000);
            assertNotNull(opened); editor = (NoteEditActivity) opened;
            getInstrumentation().waitForIdleSync();
        } finally { getInstrumentation().removeMonitor(monitor); }
    }
    private int countNotes() {
        try (Cursor cursor = target.getContentResolver().query(Notes.CONTENT_NOTE_URI,
                new String[] {NoteColumns.ID}, NoteColumns.TYPE + "=0", null, null)) {
            return cursor.getCount();
        }
    }
    private OcrController controller() { return (OcrController) activity.getFragmentManager().findFragmentByTag("ocr_session"); }
    private EditText body() { return (EditText) activity.findViewById(R.id.ocr_text); }
    private EditText title() { return (EditText) activity.findViewById(R.id.ocr_title); }
    private AlertDialog dialog() { return (AlertDialog) get(activity, OcrImportActivity.class, "mDialog"); }
    private WorkingNote workingNote() { return (WorkingNote) get(editor, NoteEditActivity.class, "mWorkingNote"); }
    private void onMain(Runnable action) {
        Throwable[] error = new Throwable[1];
        getInstrumentation().runOnMainSync(() -> { try { action.run(); } catch (Throwable failure) { error[0] = failure; } });
        getInstrumentation().waitForIdleSync();
        if (error[0] != null) { throw new AssertionError(error[0]); }
    }
    private static Object get(Object object, Class<?> owner, String name) {
        try { Field field = owner.getDeclaredField(name); field.setAccessible(true); return field.get(object); }
        catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
    }
    private static void set(Object object, Class<?> owner, String name, Object value) {
        try { Field field = owner.getDeclaredField(name); field.setAccessible(true); field.set(object, value); }
        catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
    }
    private void capture(String name) throws Exception {
        SystemClock.sleep(500);
        Bitmap bitmap = getInstrumentation().getUiAutomation().takeScreenshot();
        try (FileOutputStream stream = new FileOutputStream(new File(target.getCacheDir(), name))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream);
        } finally { bitmap.recycle(); }
    }
}
