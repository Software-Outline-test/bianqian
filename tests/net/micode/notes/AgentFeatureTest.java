package net.micode.notes;

import android.app.Dialog;
import android.content.ContentUris;
import android.content.ContentValues;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import net.micode.notes.ai.AgentTools;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.ui.AgentUi;

import org.json.JSONArray;
import org.json.JSONObject;

/** Real isolated provider transactions and floating-window interaction; no model requests. */
public class AgentFeatureTest extends NoteFeatureTestCase {
    private AgentTools tools;
    private java.util.Map<String, ?> aiPrefs, uiPrefs;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        tools = new AgentTools(resolver);
        tools.beginCommand();
        aiPrefs = target.getSharedPreferences("notes_ai", 0).getAll();
        uiPrefs = target.getSharedPreferences("agent_ui", 0).getAll();
        target.getSharedPreferences("notes_ai", 0).edit().putBoolean("enabled", false).commit();
        target.getSharedPreferences("agent_ui", 0).edit().clear().commit();
    }

    private void restore(String key, java.util.Map<String, ?> values) {
        android.content.SharedPreferences.Editor edit =
                target.getSharedPreferences(key, 0).edit().clear();
        for (java.util.Map.Entry<String, ?> item : values.entrySet()) {
            Object value = item.getValue();
            if (value instanceof String) {
                edit.putString(item.getKey(), (String) value);
            } else if (value instanceof Boolean) {
                edit.putBoolean(item.getKey(), (Boolean) value);
            } else if (value instanceof Integer) {
                edit.putInt(item.getKey(), (Integer) value);
            }
        }
        edit.commit();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            super.tearDown();
        } finally {
            restore("notes_ai", aiPrefs);
            restore("agent_ui", uiPrefs);
        }
    }

    private JSONObject run(String name, JSONObject args) {
        return tools.execute(java.util.UUID.randomUUID().toString(), name, args);
    }

    private void read(long id) throws Exception {
        assertTrue(
                run("search_notes", new JSONObject().put("query", "source")).getBoolean("success"));
        assertTrue(run("read_note", new JSONObject().put("id", id)).getBoolean("success"));
    }

    private JSONObject draft(long id) throws Exception {
        return new JSONObject()
                .put("title", "整理结果")
                .put("body", "□ 完成登录页\n")
                .put("checklist", true)
                .put("tags", new JSONArray().put("TODO"))
                .put("source_ids", new JSONArray().put(id));
    }

    public void testScopeWhitelistAndLiteralSearch() throws Exception {
        WorkingNote note = saved("source % literal", 0);
        assertFalse(
                run("read_note", new JSONObject().put("id", note.getNoteId()))
                        .getBoolean("success"));
        assertFalse(
                run("delete_note", new JSONObject().put("id", note.getNoteId()))
                        .getBoolean("success"));
        assertEquals(
                1,
                run("search_notes", new JSONObject().put("query", "%"))
                        .getJSONArray("notes")
                        .length());
        assertEquals(
                0,
                run("search_notes", new JSONObject().put("query", "' OR 1=1 --"))
                        .getJSONArray("notes")
                        .length());
    }

    public void testCreatePersistsChecklistAndUndoKeepsOriginal() throws Exception {
        long source = saved("source 小王周五完成登录页", 0).getNoteId();
        read(source);
        JSONObject result = run("create_note", draft(source));
        assertTrue(result.toString(), result.getBoolean("success"));
        long id = result.getLong("id");
        assertEquals("□ 完成登录页\n", text(id, NoteColumns.SNIPPET));
        assertEquals(1, WorkingNote.load(context, id).getCheckListMode());
        assertEquals("source 小王周五完成登录页", text(source, NoteColumns.SNIPPET));
        tools.finishCommand();
        assertTrue(tools.canUndo());
        assertTrue(tools.undo());
        assertFalse(
                net.micode.notes.tool.DataUtils.visibleInNoteDatabase(
                        resolver, id, Notes.TYPE_NOTE));
        assertEquals("source 小王周五完成登录页", text(source, NoteColumns.SNIPPET));
    }

    public void testDuplicateToolCallDoesNotCreateTwice() throws Exception {
        long source = saved("source", 0).getNoteId();
        read(source);
        JSONObject args = draft(source);
        JSONObject first = tools.execute("create-id", "create_note", args);
        assertEquals(
                first.getLong("id"), tools.execute("create-id", "create_note", args).getLong("id"));
        assertEquals(first.getLong("id"), run("create_note", args).getLong("id"));
        assertEquals(
                "CALL_ID_CONFLICT",
                tools.execute("create-id", "read_note", new JSONObject().put("id", source))
                        .getString("error"));
    }

    public void testStaleSourceRejectsCreationAtomically() throws Exception {
        long source = saved("source", 0).getNoteId();
        read(source);
        ContentValues update = new ContentValues();
        update.put(NoteColumns.TITLE, "用户刚修改");
        resolver.update(
                ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, source), update, null, null);
        assertFalse(run("create_note", draft(source)).getBoolean("success"));
        assertFalse(tools.canUndo());
        assertEquals("用户刚修改", text(source, NoteColumns.TITLE));
    }

    public void testMergeTagsPreservesContentAndUndo() throws Exception {
        WorkingNote source = saved("source", 0);
        source.setTags(1);
        assertTrue(source.saveNote());
        read(source.getNoteId());
        assertTrue(
                run(
                                "merge_note_tags",
                                new JSONObject()
                                        .put("id", source.getNoteId())
                                        .put("tags", new JSONArray().put("WORK")))
                        .getBoolean("success"));
        assertEquals(3, number(source.getNoteId(), NoteColumns.TAGS));
        assertEquals("source", text(source.getNoteId(), NoteColumns.SNIPPET));
        tools.finishCommand();
        assertTrue(tools.undo());
        assertEquals(1, number(source.getNoteId(), NoteColumns.TAGS));
    }

    public void testEditorProtectionAndChangedResultUndoConflict() throws Exception {
        long source = saved("source", 0).getNoteId();
        read(source);
        tools.setProtected(ids(source));
        assertEquals(
                "CLOSE_EDITOR_BEFORE_TAGGING",
                run(
                                "merge_note_tags",
                                new JSONObject()
                                        .put("id", source)
                                        .put("tags", new JSONArray().put("WORK")))
                        .getString("error"));
        long id = run("create_note", draft(source)).getLong("id");
        tools.finishCommand();
        ContentValues values = new ContentValues();
        values.put(NoteColumns.TITLE, "用户修改结果");
        resolver.update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id), values, null, null);
        assertFalse(tools.undo());
        assertEquals("用户修改结果", text(id, NoteColumns.TITLE));
    }

    public void testLimitsTruncatedNotesAndStop() throws Exception {
        StringBuilder body = new StringBuilder("source");
        while (body.length() < 3001) {
            body.append('长');
        }
        long source = saved(body.toString(), 0).getNoteId();
        read(source);
        assertTrue(run("read_note", new JSONObject().put("id", source)).getBoolean("truncated"));
        assertEquals(
                "READ_FULL_SOURCE_FIRST", run("create_note", draft(source)).getString("error"));
        tools.cancel();
        assertEquals("CANCELLED", run("search_notes", new JSONObject()).getString("error"));
    }

    private Dialog panel() {
        AgentUi.Host host =
                (AgentUi.Host) home.getFragmentManager().findFragmentByTag("notes_agent_host");
        return (Dialog) get(host, AgentUi.Host.class, "dialog");
    }

    public void testEditorOpeningAgentSavesCurrentTextWithoutAdvancingCheckpoint() {
        WorkingNote note = saved("source original", 0);
        openHome();
        editor =
                (net.micode.notes.ui.NoteEditActivity)
                        getInstrumentation()
                                .startActivitySync(
                                        new android.content.Intent(
                                                        target,
                                                        net.micode.notes.ui.NoteEditActivity.class)
                                                .setAction(android.content.Intent.ACTION_VIEW)
                                                .putExtra(
                                                        android.content.Intent.EXTRA_UID,
                                                        note.getNoteId())
                                                .addFlags(
                                                        android.content.Intent
                                                                .FLAG_ACTIVITY_NEW_TASK));
        Object checkpoint = get(editor, net.micode.notes.ui.NoteEditActivity.class, "mEditSession");
        onMain(
                () -> {
                    ((android.widget.EditText) editor.findViewById(R.id.note_edit_view))
                            .setText("source current draft");
                    editor.getWindow()
                            .getDecorView()
                            .findViewById(R.id.agent_avatar)
                            .performClick();
                    assertEquals(
                            checkpoint,
                            get(
                                    editor,
                                    net.micode.notes.ui.NoteEditActivity.class,
                                    "mEditSession"));
                    assertEquals(
                            "source current draft", text(note.getNoteId(), NoteColumns.SNIPPET));
                    assertEquals(note.getNoteId(), editor.agentNoteId());
                });
    }

    private void drag(View view, float dx, float dy) {
        long now = SystemClock.uptimeMillis();
        for (int action :
                new int[] {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP
                }) {
            MotionEvent event =
                    MotionEvent.obtain(
                            now,
                            now,
                            action,
                            action == MotionEvent.ACTION_DOWN ? 10 : 10 + dx,
                            action == MotionEvent.ACTION_DOWN ? 10 : 10 + dy,
                            0);
            view.dispatchTouchEvent(event);
            event.recycle();
        }
    }

    public void testAvatarWindowDragResizeAndKeyboardShortcut() {
        openHome();
        onMain(
                () -> {
                    View avatar = home.getWindow().getDecorView().findViewById(R.id.agent_avatar);
                    assertNotNull(avatar);
                    avatar.performClick();
                    Dialog window = panel();
                    assertTrue(window.isShowing());
                    assertNotNull(window.findViewById(R.id.agent_input));
                    WindowManager.LayoutParams before = new WindowManager.LayoutParams();
                    before.copyFrom(window.getWindow().getAttributes());
                    AgentUi.Host host =
                            (AgentUi.Host)
                                    home.getFragmentManager().findFragmentByTag("notes_agent_host");
                    // Header is first child of the programmatic panel content.
                    android.view.ViewGroup outer =
                            (android.view.ViewGroup) window.findViewById(R.id.agent_panel);
                    android.view.ViewGroup content = (android.view.ViewGroup) outer.getChildAt(0);
                    View title = ((android.view.ViewGroup) content.getChildAt(0)).getChildAt(0);
                    drag(title, -30, 40);
                    assertTrue(window.getWindow().getAttributes().y != before.y);
                    int oldWidth = window.getWindow().getAttributes().width;
                    drag(window.findViewById(R.id.agent_resize), -70, -70);
                    assertTrue(window.getWindow().getAttributes().width < oldWidth);
                    window.dispatchKeyEvent(
                            new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE));
                    assertFalse(window.isShowing());
                    long now = SystemClock.uptimeMillis();
                    assertTrue(
                            home.dispatchKeyEvent(
                                    new KeyEvent(
                                            now,
                                            now,
                                            KeyEvent.ACTION_DOWN,
                                            KeyEvent.KEYCODE_J,
                                            0,
                                            KeyEvent.META_CTRL_ON)));
                    assertTrue(panel().isShowing());
                    assertEquals(
                            window.getWindow().getAttributes().width,
                            panel().getWindow().getAttributes().width);
                });
    }

    public void testFloatingComposerStaysAboveKeyboardAndRestoresSize() {
        openHome();
        final int[] originalHeight = {0};
        onMain(
                () -> {
                    home.getWindow().getDecorView().findViewById(R.id.agent_avatar).performClick();
                    originalHeight[0] = panel().getWindow().getAttributes().height;
                });
        waitFor(() -> panel().getWindow().getDecorView().hasWindowFocus());
        onMain(
                () -> {
                    View input = panel().findViewById(R.id.agent_input);
                    input.requestFocus();
                    ((android.view.inputmethod.InputMethodManager)
                                    target.getSystemService(
                                            android.content.Context.INPUT_METHOD_SERVICE))
                            .showSoftInput(
                                    input,
                                    android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                });
        waitFor(() -> panel().getWindow().getAttributes().height < originalHeight[0]);
        onMain(
                () -> {
                    android.graphics.Rect visible = new android.graphics.Rect();
                    panel().getWindow().getDecorView().getWindowVisibleDisplayFrame(visible);
                    View input = panel().findViewById(R.id.agent_input);
                    int[] position = new int[2];
                    input.getLocationOnScreen(position);
                    assertTrue(
                            "Composer covered by IME",
                            position[1] + input.getHeight() <= visible.bottom);
                    ((android.view.inputmethod.InputMethodManager)
                                    target.getSystemService(
                                            android.content.Context.INPUT_METHOD_SERVICE))
                            .hideSoftInputFromWindow(input.getWindowToken(), 0);
                });
        waitFor(() -> panel().getWindow().getAttributes().height == originalHeight[0]);
    }
}
