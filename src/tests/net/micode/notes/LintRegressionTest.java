package net.micode.notes;

import android.content.Intent;
import android.database.MatrixCursor;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.widget.TextView;
import net.micode.notes.model.NoteAttachments;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.ui.NoteEditActivity;
import net.micode.notes.ui.NoteEditText;
import net.micode.notes.ui.NotesListActivity;

/** Lifecycle and resource regression checks, using only disposable note data. */
public class LintRegressionTest extends NoteFeatureTestCase {
    private static class TestSyncService extends net.micode.notes.gtask.remote.GTaskSyncService {
        private final android.app.Application application;
        int broadcasts;
        TestSyncService(android.content.Context context) {
            application = (android.app.Application) context.getApplicationContext();
        }
        @Override public android.content.Context getApplicationContext() { return application; }
        @Override public void sendBroadcast(String message) { broadcasts++; }
    }

    public void testStaleSyncCompletionDoesNotClearNewServiceState() throws Exception {
        Class<?> serviceType = net.micode.notes.gtask.remote.GTaskSyncService.class;
        Object previous = get(null, serviceType, "sRunningService");
        TestSyncService old = new TestSyncService(target), current = new TestSyncService(target);
        net.micode.notes.gtask.remote.GTaskASyncTask task =
                new net.micode.notes.gtask.remote.GTaskASyncTask(current, null);
        try {
            set(current, serviceType, "mSyncTask", task);
            set(null, serviceType, "sRunningService", new java.lang.ref.WeakReference<>(current));
            Class<?> callback = Class.forName(serviceType.getName() + "$SyncCompletion");
            java.lang.reflect.Constructor<?> constructor = callback.getDeclaredConstructor(serviceType);
            constructor.setAccessible(true);
            Object listener = constructor.newInstance(old);
            invoke(listener, "onComplete", new Class<?>[0]);
            assertTrue(net.micode.notes.gtask.remote.GTaskSyncService.isSyncing());
            assertSame(task, get(current, serviceType, "mSyncTask"));
            assertEquals(0, old.broadcasts);
            current.onDestroy();
            assertFalse(net.micode.notes.gtask.remote.GTaskSyncService.isSyncing());
        } finally { set(null, serviceType, "sRunningService", previous); }
    }

    public void testSyncCancelledBeforeExecutionDoesNotStartNetworkWork() {
        net.micode.notes.gtask.remote.GTaskASyncTask task =
                new net.micode.notes.gtask.remote.GTaskASyncTask(new TestSyncService(target), null);
        task.cancelSync();
        try {
            java.lang.reflect.Method method = task.getClass().getDeclaredMethod("doInBackground", Void[].class);
            method.setAccessible(true);
            assertEquals(net.micode.notes.gtask.remote.GTaskManager.STATE_SYNC_CANCELLED,
                    ((Integer) method.invoke(task, new Object[] {new Void[0]})).intValue());
        } catch (Exception error) { throw new AssertionError(error); }
    }

    public void testTouchBeforeEditorLayoutDoesNotCrash() {
        openHome();
        onMain(() -> {
            NoteEditText field = new NoteEditText(home, null);
            assertNull(field.getLayout());
            long now = SystemClock.uptimeMillis();
            MotionEvent event = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 4, 4, 0);
            try { field.onTouchEvent(event); } finally { event.recycle(); }
        });
    }

    public void testLateFolderQueryClosesCursorAfterActivityDestroy() {
        openHome();
        MatrixCursor cursor = new MatrixCursor(new String[] {"_id"});
        cursor.addRow(new Object[] {1L});
        onMain(() -> {
            set(home, NotesListActivity.class, "mDestroyed", true);
            Object handler = get(home, NotesListActivity.class, "mBackgroundQueryHandler");
            invoke(handler, "onQueryComplete", new Class<?>[] {int.class, Object.class, android.database.Cursor.class},
                    1, null, cursor);
            assertTrue(cursor.isClosed());
        });
    }

    public void testAttachmentCountAppearsAfterImportAndHidesAfterConfirmedRemoval() throws Exception {
        WorkingNote note = saved("abc", 0);
        openHome();
        editor = (NoteEditActivity) getInstrumentation().startActivitySync(new Intent(target, NoteEditActivity.class)
                .setAction(Intent.ACTION_VIEW).putExtra(Intent.EXTRA_UID, note.getNoteId())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        NoteAttachments.Entry entry = new NoteAttachments.Entry(android.net.Uri.parse("content://documents.test/count"),
                "sample.txt", "text/plain");
        onMain(() -> {
            Object controller = get(editor, NoteEditActivity.class, "mAttachmentImport");
            set(controller, controller.getClass(), "pending", entry);
            editor.consumeAttachmentResult();
        });
        onMain(() -> {
            assertEquals(editor.getString(R.string.note_attachment_count, 1) + "    "
                    + editor.getString(R.string.note_word_count, 3),
                    ((TextView) editor.findViewById(R.id.note_word_count)).getText().toString());
            ((android.app.AlertDialog) get(editor, NoteEditActivity.class, "mFeatureDialog")).dismiss();
            invoke(editor, "showAttachmentActions", new Class<?>[] {NoteAttachments.Entry.class}, entry);
        });
        onMain(() -> {
            android.app.AlertDialog actions = (android.app.AlertDialog) get(editor, NoteEditActivity.class, "mFeatureDialog");
            actions.getListView().performItemClick(actions.getListView().getChildAt(1), 1, 1);
        });
        onMain(() -> ((android.app.AlertDialog) get(editor, NoteEditActivity.class, "mFeatureDialog"))
                .getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick());
        onMain(() -> assertEquals(editor.getString(R.string.note_word_count, 3),
                ((TextView) editor.findViewById(R.id.note_word_count)).getText().toString()));
    }

    public void testPrivateEditorIsNotAnImplicitViewTarget() {
        Intent intent = new Intent(Intent.ACTION_VIEW).setType("vnd.android.cursor.item/text_note")
                .setPackage(target.getPackageName());
        assertTrue(target.getPackageManager().queryIntentActivities(intent, 0).isEmpty());
    }
}
