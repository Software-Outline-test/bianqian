package net.micode.notes;

import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.content.ContentProviderClient;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.sqlite.SQLiteException;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.preference.PreferenceManager;
import android.test.InstrumentationTestCase;
import android.test.RenamingDelegatingContext;
import android.test.mock.MockContentResolver;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ListView;
import android.widget.PopupMenu;

import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.NotesDatabaseHelper;
import net.micode.notes.data.NotesProvider;
import net.micode.notes.model.NoteOrdering;
import net.micode.notes.model.RecycleBin;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.ui.NoteEditActivity;
import net.micode.notes.ui.NoteItemData;
import net.micode.notes.ui.NotesListActivity;
import net.micode.notes.ui.NotesListAdapter;
import net.micode.notes.ui.NotesListItem;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/** Shared isolated SQLite and Activity fixtures for feature integration tests. */
public abstract class NoteFeatureTestCase extends InstrumentationTestCase {
    protected Context target, context;
    protected MockContentResolver resolver;
    protected NotesDatabaseHelper helper;
    protected FaultProvider provider;
    protected NotesListActivity home;
    protected NoteEditActivity editor;
    protected ContentProviderClient client;
    protected NotesProvider liveProvider;
    protected Object originalHelper;
    protected SharedPreferences intro, ordering;
    protected boolean hadIntro, introValue, hadSort;
    protected int sortValue;

    @Override protected void setUp() throws Exception {
        super.setUp();
        target = getInstrumentation().getTargetContext();
        resolver = new MockContentResolver(target);
        Context database = new RenamingDelegatingContext(target, "pin_sort_test_" + System.nanoTime() + "_");
        context = new ContextWrapper(database) {
            @Override public ContentResolver getContentResolver() { return resolver; }
        };
        helper = new NotesDatabaseHelper(context);
        provider = new FaultProvider();
        ProviderInfo info = new ProviderInfo(); info.authority = Notes.AUTHORITY;
        provider.attachInfo(context, info); resolver.addProvider(Notes.AUTHORITY, provider);
        helper.getWritableDatabase();
        intro = PreferenceManager.getDefaultSharedPreferences(target);
        hadIntro = intro.contains("net.micode.notes.introduction");
        introValue = intro.getBoolean("net.micode.notes.introduction", false);
        intro.edit().putBoolean("net.micode.notes.introduction", true).commit();
        ordering = target.getSharedPreferences(NoteOrdering.PREFERENCES, Context.MODE_PRIVATE);
        hadSort = ordering.contains(NoteOrdering.SORT_KEY);
        sortValue = ordering.getInt(NoteOrdering.SORT_KEY, 0);
        NoteOrdering.save(target, NoteOrdering.MODIFIED);
    }

    @Override protected void tearDown() throws Exception {
        try {
            onMain(() -> { if (editor != null) { editor.finish(); } if (home != null) { home.finish(); } });
            if (liveProvider != null) {
                set(liveProvider, NotesProvider.class, "mHelper", originalHelper);
                client.release();
            }
            String path = new File(helper.getWritableDatabase().getPath()).getName();
            helper.close(); target.deleteDatabase(path);
            SharedPreferences.Editor edit = intro.edit();
            if (hadIntro) { edit.putBoolean("net.micode.notes.introduction", introValue); }
            else { edit.remove("net.micode.notes.introduction"); }
            edit.commit(); edit = ordering.edit();
            if (hadSort) { edit.putInt(NoteOrdering.SORT_KEY, sortValue); }
            else { edit.remove(NoteOrdering.SORT_KEY); }
            edit.commit();
        } finally { super.tearDown(); }
    }

    protected WorkingNote saved(String body, long folder) {
        WorkingNote note = WorkingNote.createEmptyNote(context, folder, AppWidgetManager.INVALID_APPWIDGET_ID,
                Notes.TYPE_WIDGET_INVALIDE, 0);
        note.setWorkingText(body); assertTrue(note.saveNote()); return note;
    }
    protected long folder(String name, long parent) {
        ContentValues v = new ContentValues(); v.put(NoteColumns.TYPE, Notes.TYPE_FOLDER);
        v.put(NoteColumns.SNIPPET, name); v.put(NoteColumns.PARENT_ID, parent);
        return ContentUris.parseId(resolver.insert(Notes.CONTENT_NOTE_URI, v));
    }
    protected void date(long id, long modified, long created) {
        ContentValues v = new ContentValues(); v.put(NoteColumns.MODIFIED_DATE, modified); v.put(NoteColumns.CREATED_DATE, created);
        resolver.update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id), v, null, null);
    }
    protected String text(long id, String column) {
        try (Cursor c = resolver.query(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id), new String[] {column}, null, null, null)) {
            assertTrue(c.moveToFirst()); return c.getString(0);
        }
    }
    protected long number(long id, String column) { return Long.parseLong(text(id, column)); }
    protected HashSet<Long> ids(Long... values) { return new HashSet<Long>(Arrays.asList(values)); }
    protected List<Long> ordered(int mode) {
        ArrayList<Long> result = new ArrayList<Long>();
        String[] projection = (String[]) get(null, NoteItemData.class, "PROJECTION");
        try (Cursor c = NoteOrdering.query(resolver, projection, RecycleBin.ACTIVE + " AND " + NoteColumns.ID + ">0",
                null, mode, Locale.ENGLISH)) {
            while (c.moveToNext()) { result.add(c.getLong(c.getColumnIndexOrThrow(NoteColumns.ID))); }
        }
        return result;
    }
    protected void openHome() {
        client = target.getContentResolver().acquireContentProviderClient(Notes.CONTENT_NOTE_URI);
        liveProvider = (NotesProvider) client.getLocalContentProvider();
        originalHelper = get(liveProvider, NotesProvider.class, "mHelper");
        set(liveProvider, NotesProvider.class, "mHelper", helper);
        home = (NotesListActivity) getInstrumentation().startActivitySync(new Intent(target, NotesListActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
    protected void chooseSort(int mode) {
        assertTrue(getInstrumentation().invokeMenuActionSync(home, R.id.menu_sort_notes, 0));
        onMain(() -> {
            AlertDialog dialog = (AlertDialog) get(home, NotesListActivity.class, "mSortDialog");
            dialog.getListView().performItemClick(dialog.getListView().getChildAt(mode), mode, mode);
        });
    }
    protected void mouse(long id, boolean secondary) {
        onMain(() -> {
            View item = row(id); assertNotNull(item);
            float x = item.getWidth() / 2f, y = item.getTop() + item.getHeight() / 2f;
            dispatch(MotionEvent.ACTION_DOWN, secondary ? MotionEvent.BUTTON_SECONDARY : MotionEvent.BUTTON_PRIMARY, x, y, false);
            dispatch(MotionEvent.ACTION_UP, 0, x, y, false);
        });
    }
    protected void dispatch(int action, int buttons, float x, float y, boolean generic) {
        MotionEvent.PointerProperties p = new MotionEvent.PointerProperties(); p.id = 0; p.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords c = new MotionEvent.PointerCoords(); c.x = x; c.y = y; c.pressure = 1; c.size = 1;
        long now = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(now, now, action, 1, new MotionEvent.PointerProperties[] {p},
                new MotionEvent.PointerCoords[] {c}, 0, buttons, 1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try { if (generic) { list().dispatchGenericMotionEvent(event); } else { list().dispatchTouchEvent(event); } }
        finally { event.recycle(); }
    }
    protected void waitRows(Long... expectedPrefix) {
        waitFor(() -> {
            if (adapter().getCount() < expectedPrefix.length) { return false; }
            for (int i = 0; i < expectedPrefix.length; i++) {
                if (adapter().getItemId(i) != expectedPrefix[i]) { return false; }
            }
            return list().getChildCount() > 0;
        });
    }
    protected void waitPinned(long id, boolean pinned) {
        waitFor(() -> row(id) != null && row(id).getItemData().isPinned() == pinned);
    }
    protected void waitName(long id, String name) {
        waitFor(() -> row(id) != null && row(id).getItemData().getSnippet().equals(name));
    }
    protected void waitFolder(long id) { waitFor(() -> (Long) get(home, NotesListActivity.class, "mCurrentFolderId") == id); }
    protected interface Ready { boolean check(); }
    protected void waitFor(Ready ready) {
        long end = SystemClock.uptimeMillis() + 6000; boolean[] done = new boolean[1];
        while (SystemClock.uptimeMillis() < end) {
            onMain(() -> done[0] = ready.check());
            if (done[0]) { return; } SystemClock.sleep(30);
        }
        fail("List did not reach expected state");
    }
    protected NotesListItem row(long id) {
        for (int i = 0; i < list().getChildCount(); i++) {
            View v = list().getChildAt(i);
            if (v instanceof NotesListItem && ((NotesListItem) v).getItemData().getId() == id) { return (NotesListItem) v; }
        }
        return null;
    }
    protected ListView list() { return (ListView) home.findViewById(R.id.notes_list); }
    protected NotesListAdapter adapter() { return (NotesListAdapter) get(home, NotesListActivity.class, "mNotesListAdapter"); }
    protected PopupMenu popup() { return (PopupMenu) get(home, NotesListActivity.class, "mItemPopup"); }
    protected void onMain(Runnable action) {
        Throwable[] error = new Throwable[1];
        getInstrumentation().runOnMainSync(() -> { try { action.run(); } catch (Throwable e) { error[0] = e; } });
        getInstrumentation().waitForIdleSync();
        if (error[0] != null) { throw new AssertionError(error[0]); }
    }
    protected static Object get(Object object, Class<?> owner, String name) {
        try { Field f = owner.getDeclaredField(name); f.setAccessible(true); return f.get(object); }
        catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
    protected static void set(Object object, Class<?> owner, String name, Object value) {
        try { Field f = owner.getDeclaredField(name); f.setAccessible(true); f.set(object, value); }
        catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
    protected static void invoke(Object object, String name, Class<?>[] types, Object... args) {
        try { Method m = object.getClass().getDeclaredMethod(name, types); m.setAccessible(true); m.invoke(object, args); }
        catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
    protected void capture(String name) throws Exception {
        SystemClock.sleep(500); Bitmap image = getInstrumentation().getUiAutomation().takeScreenshot();
        try (FileOutputStream out = new FileOutputStream(new File(target.getCacheDir(), name))) {
            image.compress(Bitmap.CompressFormat.PNG, 100, out);
        } finally { image.recycle(); }
    }
    protected class FaultProvider extends NotesProvider {
        boolean failBefore, failAfter;
        @Override public boolean onCreate() { set(this, NotesProvider.class, "mHelper", helper); return true; }
        @Override public int update(android.net.Uri uri, ContentValues values, String selection, String[] args) {
            if (failBefore) { throw new SQLiteException("Injected failure before update"); }
            int result = super.update(uri, values, selection, args);
            if (failAfter) { throw new SQLiteException("Injected failure after update"); }
            return result;
        }
    }
}
