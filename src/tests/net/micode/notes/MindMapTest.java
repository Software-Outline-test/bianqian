package net.micode.notes;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;

import net.micode.notes.ai.AgentTools;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.gtask.data.SqlData;
import net.micode.notes.model.MindMap;
import net.micode.notes.model.NoteEditSession;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.ui.NoteEditActivity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * Structured trees, actual persistence/rollback, native editor interactions, and journal guards.
 */
public class MindMapTest extends NoteFeatureTestCase {
    public void testReadOnlyFitIncludesWholeLargeMap() {
        MindMap large = MindMap.single("主题");
        for (int i = 0; i < 30; i++) { large.add("root", "分支 " + i); }
        String original = large.json();
        onMain(() -> {
            net.micode.notes.ui.MindMapView view = new net.micode.notes.ui.MindMapView(target);
            view.setReadOnly(true);
            view.setMap(large);
            view.layout(0, 0, 320, 160);
            view.fit();
            float zoom = (Float) get(view, view.getClass(), "zoom");
            float width = (Float) get(view, view.getClass(), "mapWidth");
            float height = (Float) get(view, view.getClass(), "mapHeight");
            assertTrue(width * zoom <= 320f);
            assertTrue(height * zoom <= 160f);
            assertTrue(zoom < .85f);
            assertTrue((Float) get(view, view.getClass(), "offsetX") >= 0f);
            assertTrue((Float) get(view, view.getClass(), "offsetY") >= 0f);
        });
        assertEquals(original, large.json());
    }

    public void testZoomPreservesCenterAndFitResetsViewport() {
        onMain(() -> {
            net.micode.notes.ui.MindMapView view = new net.micode.notes.ui.MindMapView(target);
            view.setReadOnly(true);
            view.setMap(map());
            view.layout(0, 0, 640, 400);
            view.fit();
            float initial = (Float) get(view, view.getClass(), "zoom");
            float left = (Float) get(view, view.getClass(), "offsetX");
            float top = (Float) get(view, view.getClass(), "offsetY");
            view.zoomBy(1.25f);
            float enlarged = (Float) get(view, view.getClass(), "zoom");
            assertTrue(enlarged > initial);
            assertEquals((320f - left) / initial,
                    (320f - (Float) get(view, view.getClass(), "offsetX")) / enlarged, .01f);
            assertEquals((200f - top) / initial,
                    (200f - (Float) get(view, view.getClass(), "offsetY")) / enlarged, .01f);
            view.zoomBy(.8f);
            assertEquals(initial, (Float) get(view, view.getClass(), "zoom"), .0001f);
            view.zoomBy(Float.NaN);
            assertEquals(initial, (Float) get(view, view.getClass(), "zoom"), .0001f);
            view.zoomBy(100f);
            assertEquals(2.5f, (Float) get(view, view.getClass(), "zoom"), .0001f);
            view.fit();
            assertEquals(initial, (Float) get(view, view.getClass(), "zoom"), .0001f);
            assertEquals(left, (Float) get(view, view.getClass(), "offsetX"), .01f);
            assertEquals(top, (Float) get(view, view.getClass(), "offsetY"), .01f);
        });
    }

    private MindMap map() {
        MindMap map = MindMap.single("主题");
        String a = map.add("root", "分支 A");
        map.add(a, "要点");
        map.add("root", "分支 B");
        return map;
    }

    public void testTreeEditsKeepOutlineAndRejectCycles() {
        MindMap map = map();
        String a = map.children("root").get(0).id,
                b = map.children("root").get(1).id,
                child = map.children(a).get(0).id;
        map.rename(child, "重命名");
        map.move(child, b);
        assertTrue(map.outline().contains("重命名"));
        String before = map.json();
        try {
            map.move(b, child);
            fail();
        } catch (IllegalArgumentException expected) {
        }
        assertEquals(before, map.json());
        map.delete(b);
        assertEquals(2, map.nodes().size());
        assertFalse(map.outline().contains("重命名"));
    }

    public void testParserRejectsOrphansDuplicateRootsAndDepth() throws Exception {
        for (JSONArray nodes :
                new JSONArray[] {
                    new JSONArray()
                            .put(
                                    new JSONObject()
                                            .put("id", "r")
                                            .put("parent", JSONObject.NULL)
                                            .put("text", "r"))
                            .put(
                                    new JSONObject()
                                            .put("id", "x")
                                            .put("parent", "missing")
                                            .put("text", "x")),
                    new JSONArray()
                            .put(
                                    new JSONObject()
                                            .put("id", "r")
                                            .put("parent", JSONObject.NULL)
                                            .put("text", "r"))
                            .put(
                                    new JSONObject()
                                            .put("id", "x")
                                            .put("parent", JSONObject.NULL)
                                            .put("text", "x"))
                }) {
            try {
                MindMap.parse(new JSONObject().put("version", 1).put("nodes", nodes).toString());
                fail();
            } catch (IllegalArgumentException expected) {
            }
        }
        MindMap map = MindMap.single("主题");
        String id = "root";
        for (int i = 0; i < 5; i++) {
            id = map.add(id, "层级");
        }
        String before = map.json();
        try {
            map.add(id, "过深");
            fail();
        } catch (IllegalArgumentException expected) {
        }
        assertEquals(before, map.json());
    }

    public void testSaveReloadAndExplicitCheckpointRollback() {
        MindMap map = map();
        WorkingNote note = saved(map.outline(), 0);
        note.setMindMap(map.json());
        assertTrue(note.saveNote());
        WorkingNote loaded = WorkingNote.load(context, note.getNoteId());
        assertEquals(map.json(), loaded.getMindMap());
        NoteEditSession checkpoint = loaded.beginEditSession();
        map.rename("root", "新主题");
        loaded.setMindMap(map.json());
        loaded.setWorkingText(map.outline());
        assertTrue(checkpoint.hasChanges(loaded));
        assertTrue(loaded.saveNote());
        assertTrue(loaded.discardChanges(checkpoint));
        WorkingNote restored = WorkingNote.load(context, note.getNoteId());
        assertEquals("主题", MindMap.parse(restored.getMindMap()).root().text);
        assertTrue(restored.getContent().startsWith("主题"));
    }

    public void testMapSurvivesSyncSerializationAndLegacyPayload() throws Exception {
        WorkingNote note = saved("提纲", 0);
        note.setMindMap(map().json());
        assertTrue(note.saveNote());
        try (android.database.Cursor cursor =
                resolver.query(
                        Notes.CONTENT_DATA_URI,
                        SqlData.PROJECTION_DATA,
                        Notes.DataColumns.NOTE_ID + "=?",
                        new String[] {String.valueOf(note.getNoteId())},
                        null)) {
            assertTrue(cursor.moveToFirst());
            SqlData data = new SqlData(context, cursor);
            JSONObject json = data.getContent();
            assertEquals(note.getMindMap(), json.getString(Notes.TextNote.MIND_MAP));
            json.remove(Notes.TextNote.MIND_MAP);
            data.setContent(json);
            assertEquals(note.getMindMap(), data.getContent().getString(Notes.TextNote.MIND_MAP));
        }
    }

    private JSONObject execute(AgentTools tools, String name, JSONObject args) {
        return tools.execute(java.util.UUID.randomUUID().toString(), name, args);
    }

    private void searchRead(AgentTools tools, long id, String query) throws Exception {
        assertTrue(
                execute(tools, "search_notes", new JSONObject().put("query", query))
                        .getBoolean("success"));
        assertTrue(
                execute(tools, "read_note", new JSONObject().put("id", id)).getBoolean("success"));
    }

    public void testAgentSavesEditableMapAndUndoKeepsSource() throws Exception {
        long source = saved("source 原始资料", 0).getNoteId();
        AgentTools tools = new AgentTools(resolver);
        tools.beginCommand();
        searchRead(tools, source, "source");
        JSONObject args =
                new JSONObject()
                        .put("title", "结果图")
                        .put("nodes", new JSONObject(map().json()).getJSONArray("nodes"))
                        .put("source_ids", new JSONArray().put(source));
        JSONObject result = execute(tools, "create_mind_map", args);
        assertTrue(result.toString(), result.getBoolean("success"));
        long id = result.getLong("id");
        WorkingNote output = WorkingNote.load(context, id);
        assertFalse(output.getMindMap().isEmpty());
        assertEquals(MindMap.parse(output.getMindMap()).outline(), output.getContent());
        tools.finishCommand();
        assertTrue(tools.undo());
        assertEquals("source 原始资料", text(source, NoteColumns.SNIPPET));
        assertFalse(
                net.micode.notes.tool.DataUtils.visibleInNoteDatabase(
                        resolver, id, Notes.TYPE_NOTE));
    }

    public void testMultiLevelUndoRestoresEarlierVersionGuards() throws Exception {
        long id = saved("source", 0).getNoteId();
        AgentTools tools = new AgentTools(resolver);
        for (String tag : new String[] {"WORK", "IMPORTANT"}) {
            tools.beginCommand();
            searchRead(tools, id, "source");
            assertTrue(
                    execute(
                                    tools,
                                    "merge_note_tags",
                                    new JSONObject()
                                            .put("id", id)
                                            .put("tags", new JSONArray().put(tag)))
                            .getBoolean("success"));
            tools.finishCommand();
        }
        assertEquals(2, tools.undoDepth());
        assertTrue(tools.undo());
        assertEquals(2, number(id, NoteColumns.TAGS));
        assertTrue(tools.undo());
        assertEquals(0, number(id, NoteColumns.TAGS));
    }

    public void testUndoCreatedNoteAfterLaterTagCommand() throws Exception {
        AgentTools tools = new AgentTools(resolver);
        tools.beginCommand();
        long id =
                execute(
                                tools,
                                "create_note",
                                new JSONObject().put("title", "结果").put("body", "source generated"))
                        .getLong("id");
        tools.finishCommand();
        tools.beginCommand();
        searchRead(tools, id, "source");
        assertTrue(
                execute(
                                tools,
                                "merge_note_tags",
                                new JSONObject()
                                        .put("id", id)
                                        .put("tags", new JSONArray().put("WORK")))
                        .getBoolean("success"));
        tools.finishCommand();
        assertTrue(tools.undo());
        assertTrue(tools.undo());
        assertFalse(
                net.micode.notes.tool.DataUtils.visibleInNoteDatabase(
                        resolver, id, Notes.TYPE_NOTE));
    }

    public void testChangedMindMapResultRejectsUndo() throws Exception {
        AgentTools tools = new AgentTools(resolver);
        tools.beginCommand();
        long id =
                execute(
                                tools,
                                "create_mind_map",
                                new JSONObject()
                                        .put("title", "结果")
                                        .put(
                                                "nodes",
                                                new JSONObject(map().json()).getJSONArray("nodes")))
                        .getLong("id");
        tools.finishCommand();
        WorkingNote note = WorkingNote.load(context, id);
        MindMap changed = MindMap.parse(note.getMindMap());
        changed.add("root", "用户添加");
        note.setMindMap(changed.json());
        note.setWorkingText(changed.outline());
        assertTrue(note.saveNote());
        assertFalse(tools.undo());
        assertTrue(WorkingNote.load(context, id).getContent().contains("用户添加"));
    }

    public void testBoundedUndoKeepsMostRecentTenCommands() throws Exception {
        AgentTools tools = new AgentTools(resolver);
        for (int i = 0; i < 11; i++) {
            tools.beginCommand();
            assertTrue(
                    execute(
                                    tools,
                                    "create_note",
                                    new JSONObject().put("title", "结果" + i).put("body", "生成内容"))
                            .getBoolean("success"));
            tools.finishCommand();
        }
        assertEquals(10, tools.undoDepth());
        for (int i = 0; i < 10; i++) {
            assertTrue(tools.undo());
        }
        assertFalse(tools.canUndo());
    }

    public void testNativeNodeEditorAppliesAndCanDiscardToCheckpoint() throws Exception {
        WorkingNote note = saved("原始正文保持可编辑", 0);
        note.setMindMap(map().json());
        assertTrue(note.saveNote());
        openHome();
        editor =
                (NoteEditActivity)
                        getInstrumentation()
                                .startActivitySync(
                                        new Intent(target, NoteEditActivity.class)
                                                .setAction(Intent.ACTION_VIEW)
                                                .putExtra(Intent.EXTRA_UID, note.getNoteId())
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        getInstrumentation().waitForIdleSync();
        SystemClock.sleep(500);
        android.graphics.Bitmap screenshot =
                getInstrumentation().getUiAutomation().takeScreenshot();
        try (java.io.FileOutputStream file =
                new java.io.FileOutputStream(
                        new java.io.File(target.getCacheDir(), "agent-inline-note-map.png"))) {
            screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, file);
        }
        screenshot.recycle();
        onMain(
                () -> {
                    assertEquals(
                            2,
                            ((android.widget.LinearLayout)
                                            editor.findViewById(R.id.mind_map_section))
                                    .getChildCount());
                    assertEquals(
                            android.view.View.GONE,
                            editor.findViewById(R.id.mind_map_node_text).getVisibility());
                    assertTrue(editor.findViewById(R.id.note_edit_view).isEnabled());
                    net.micode.notes.ui.MindMapView canvas =
                            editor.findViewById(R.id.note_mind_map);
                    java.util.Map<?, ?> boxes =
                            (java.util.Map<?, ?>)
                                    get(canvas, net.micode.notes.ui.MindMapView.class, "boxes");
                    Object root = boxes.get("root");
                    android.graphics.RectF rect =
                            (android.graphics.RectF) get(root, root.getClass(), "rect");
                    float zoom = (Float) get(canvas, canvas.getClass(), "zoom");
                    float x =
                            rect.centerX() * zoom
                                    + (Float) get(canvas, canvas.getClass(), "offsetX");
                    float y =
                            rect.centerY() * zoom
                                    + (Float) get(canvas, canvas.getClass(), "offsetY");
                    long time = SystemClock.uptimeMillis();
                    android.view.MotionEvent down =
                            android.view.MotionEvent.obtain(time, time, 0, x, y, 0);
                    android.view.MotionEvent up =
                            android.view.MotionEvent.obtain(time, time + 30, 1, x, y, 0);
                    canvas.dispatchTouchEvent(down);
                    canvas.dispatchTouchEvent(up);
                    down.recycle();
                    up.recycle();
                    android.widget.EditText text = editor.findViewById(R.id.mind_map_node_text);
                    assertTrue("Tap node focuses text without an edit button", text.hasFocus());
                    assertSame(canvas, text.getParent());
                    assertTrue(text.getX() >= 0 && text.getY() >= 0);
                    assertTrue(
                            text.getY() + text.getLayoutParams().height <= canvas.getHeight() + 1);
                    text.setText("手动编辑主题");
                    assertTrue(editor.prepareAgent());
                    WorkingNote working =
                            (WorkingNote) get(editor, NoteEditActivity.class, "mWorkingNote");
                    assertEquals("手动编辑主题", MindMap.parse(working.getMindMap()).root().text);
                    assertEquals("原始正文保持可编辑", working.getContent());
                    assertTrue(
                            working.discardChanges(
                                    (NoteEditSession)
                                            get(editor, NoteEditActivity.class, "mEditSession")));
                });
        assertEquals(
                "主题",
                MindMap.parse(WorkingNote.load(context, note.getNoteId()).getMindMap())
                        .root()
                        .text);
        assertEquals("原始正文保持可编辑", text(note.getNoteId(), NoteColumns.SNIPPET));
    }

    public void testAttachMapPreservesOriginalAndUndoRestoresMapSlot() throws Exception {
        WorkingNote note = saved("√ 已完成\n□ 原待办\n", 0);
        note.setCheckListMode(Notes.TextNote.MODE_CHECK_LIST);
        note.setTitle("原始标题");
        note.setTags(2);
        assertTrue(note.saveNote());
        String body = note.getContent();
        AgentTools tools = new AgentTools(resolver);
        tools.beginCommand();
        searchRead(tools, note.getNoteId(), "已完成");
        JSONObject result =
                execute(
                        tools,
                        "set_note_mind_map",
                        new JSONObject()
                                .put("id", note.getNoteId())
                                .put("nodes", new JSONObject(map().json()).getJSONArray("nodes")));
        assertTrue(result.toString(), result.getBoolean("success"));
        assertEquals(note.getNoteId(), result.getLong("id"));
        WorkingNote after = WorkingNote.load(context, note.getNoteId());
        assertEquals(body, after.getContent());
        assertEquals("原始标题", after.getTitle());
        assertEquals(2, after.getTags());
        assertEquals(1, after.getCheckListMode());
        tools.finishCommand();
        assertTrue(tools.undo());
        assertEquals("", WorkingNote.load(context, note.getNoteId()).getMindMap());
        assertEquals(body, text(note.getNoteId(), NoteColumns.SNIPPET));
    }

    public void testDestinationRoutesLegacyCreateAndRejectsWrongWrite() throws Exception {
        WorkingNote note = saved("source body", 0);
        note.setTitle("保持标题");
        assertTrue(note.saveNote());
        AgentTools tools = new AgentTools(resolver);
        tools.beginCommand();
        tools.setDestination(note.getNoteId(), "map");
        searchRead(tools, note.getNoteId(), "source");
        JSONObject result =
                execute(
                        tools,
                        "create_mind_map",
                        new JSONObject()
                                .put("title", "不应另存")
                                .put("nodes", new JSONObject(map().json()).getJSONArray("nodes"))
                                .put("source_ids", new JSONArray().put(note.getNoteId())));
        assertTrue(result.toString(), result.getBoolean("success"));
        assertEquals(note.getNoteId(), result.getLong("id"));
        tools.finishCommand();
        tools.beginCommand();
        tools.allowOriginalUpdates(true);
        tools.setDestination(note.getNoteId(), "append");
        searchRead(tools, note.getNoteId(), "source");
        assertEquals(
                "DESTINATION_MISMATCH",
                execute(
                                tools,
                                "update_note",
                                new JSONObject()
                                        .put("id", note.getNoteId())
                                        .put("mode", "replace")
                                        .put("body", "wrong"))
                        .getString("error"));
        assertTrue(
                execute(
                                tools,
                                "create_note",
                                new JSONObject().put("title", "不应改名").put("body", "摘要"))
                        .getBoolean("success"));
        WorkingNote after = WorkingNote.load(context, note.getNoteId());
        assertEquals("source body\n\n摘要", after.getContent());
        assertEquals("保持标题", after.getTitle());
        assertFalse(after.getMindMap().isEmpty());
        tools.finishCommand();
        assertTrue(tools.undo());
        assertTrue(tools.undo());
        assertEquals("", WorkingNote.load(context, note.getNoteId()).getMindMap());
    }

    public void testHumanDefaultsRespectExplicitNewAndInput() {
        for (String request : new String[] {"生成思维导图不要另存", "生成思维导图不修改原文",
                "重新生成思维导图替换旧导图", "汇总多篇笔记", "生成思维导图", "提取待办",
                "摘要", "整理笔记", "润色", "整理识别文字"}) {
            assertEquals(request, "reply",
                    net.micode.notes.ai.AgentWritePolicy.resolve(request, true));
        }
        assertEquals("new", net.micode.notes.ai.AgentWritePolicy.resolve("生成思维导图另存", true));
        assertEquals("map", net.micode.notes.ai.AgentWritePolicy.resolve("生成思维导图保存到原便签", true));
    }

    public void testAppendKeepsCompletedChecklistAndCanUndo() throws Exception {
        WorkingNote note = saved("√ 已完成\n□ 原待办\n", 0);
        note.setCheckListMode(Notes.TextNote.MODE_CHECK_LIST);
        assertTrue(note.saveNote());
        String before = note.getContent();
        AgentTools tools = new AgentTools(resolver);
        tools.beginCommand();
        tools.allowOriginalUpdates(true);
        searchRead(tools, note.getNoteId(), "已完成");
        JSONObject result =
                execute(
                        tools,
                        "update_note",
                        new JSONObject()
                                .put("id", note.getNoteId())
                                .put("mode", "append")
                                .put("body", "□ 新待办")
                                .put("checklist", true));
        assertTrue(result.toString(), result.getBoolean("success"));
        WorkingNote after = WorkingNote.load(context, note.getNoteId());
        assertTrue(after.getContent().startsWith(before));
        assertEquals(Notes.TextNote.MODE_CHECK_LIST, after.getCheckListMode());
        tools.finishCommand();
        assertTrue(tools.undo());
        assertEquals(before, WorkingNote.load(context, note.getNoteId()).getContent());
    }

    public void testReplacingMapAndUndoRestoresNodesAndOutline() throws Exception {
        MindMap original = map();
        WorkingNote note = saved(original.outline(), 0);
        note.setMindMap(original.json());
        assertTrue(note.saveNote());
        AgentTools tools = new AgentTools(resolver);
        tools.beginCommand();
        tools.allowOriginalUpdates(true);
        searchRead(tools, note.getNoteId(), "主题");
        MindMap changed = MindMap.single("新的根");
        JSONObject result =
                execute(
                        tools,
                        "update_note",
                        new JSONObject()
                                .put("id", note.getNoteId())
                                .put("mode", "replace")
                                .put(
                                        "nodes",
                                        new JSONObject(changed.json()).getJSONArray("nodes")));
        assertTrue(result.toString(), result.getBoolean("success"));
        assertEquals(
                "新的根",
                MindMap.parse(WorkingNote.load(context, note.getNoteId()).getMindMap())
                        .root()
                        .text);
        tools.finishCommand();
        assertTrue(tools.undo());
        assertEquals(original.json(), WorkingNote.load(context, note.getNoteId()).getMindMap());
        assertEquals(original.outline(), text(note.getNoteId(), NoteColumns.SNIPPET));
    }

    public void testOriginalUpdateRequiresLocalConsentReadAndFreshVersion() throws Exception {
        long id = saved("source original", 0).getNoteId();
        AgentTools tools = new AgentTools(resolver);
        tools.beginCommand();
        JSONObject args = new JSONObject().put("id", id).put("mode", "replace").put("body", "修改结果");
        assertEquals(
                "ORIGINAL_UPDATE_NEEDS_USER_CHOICE",
                execute(tools, "update_note", args).getString("error"));
        tools.allowOriginalUpdates(true);
        assertEquals("READ_NOTE_FIRST", execute(tools, "update_note", args).getString("error"));
        searchRead(tools, id, "source");
        tools.setProtected(ids(id));
        assertFalse(execute(tools, "update_note", args).getBoolean("success"));
        tools.setProtected(ids());
        ContentValues values = new ContentValues();
        values.put(NoteColumns.TITLE, "用户刚改名");
        resolver.update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id), values, null, null);
        assertFalse(execute(tools, "update_note", args).getBoolean("success"));
        assertEquals("source original", text(id, NoteColumns.SNIPPET));
    }

    public void testInterleavedEditAndTagCommandsUndoInOrder() throws Exception {
        long id = saved("source", 0).getNoteId();
        AgentTools tools = new AgentTools(resolver);
        tools.beginCommand();
        tools.allowOriginalUpdates(true);
        searchRead(tools, id, "source");
        assertTrue(
                execute(
                                tools,
                                "update_note",
                                new JSONObject()
                                        .put("id", id)
                                        .put("mode", "append")
                                        .put("body", "追加"))
                        .getBoolean("success"));
        tools.finishCommand();
        tools.beginCommand();
        searchRead(tools, id, "source");
        assertTrue(
                execute(
                                tools,
                                "merge_note_tags",
                                new JSONObject()
                                        .put("id", id)
                                        .put("tags", new JSONArray().put("WORK")))
                        .getBoolean("success"));
        tools.finishCommand();
        tools.beginCommand();
        tools.allowOriginalUpdates(true);
        searchRead(tools, id, "source");
        assertTrue(
                execute(
                                tools,
                                "update_note",
                                new JSONObject()
                                        .put("id", id)
                                        .put("mode", "replace")
                                        .put("body", "替换"))
                        .getBoolean("success"));
        tools.finishCommand();
        assertTrue(tools.undo());
        assertTrue(text(id, NoteColumns.SNIPPET).contains("追加"));
        assertEquals(2, number(id, NoteColumns.TAGS));
        assertTrue(tools.undo());
        assertEquals(0, number(id, NoteColumns.TAGS));
        assertTrue(tools.undo());
        assertEquals("source", text(id, NoteColumns.SNIPPET));
    }

    public void testSingleTaskTagEditTagRollsBackToOriginal() throws Exception {
        long id = saved("source", 0).getNoteId();
        AgentTools tools = new AgentTools(resolver);
        tools.beginCommand();
        tools.allowOriginalUpdates(true);
        searchRead(tools, id, "source");
        execute(
                tools,
                "merge_note_tags",
                new JSONObject().put("id", id).put("tags", new JSONArray().put("WORK")));
        assertTrue(
                execute(
                                tools,
                                "update_note",
                                new JSONObject()
                                        .put("id", id)
                                        .put("mode", "append")
                                        .put("body", "追加"))
                        .getBoolean("success"));
        execute(
                tools,
                "merge_note_tags",
                new JSONObject().put("id", id).put("tags", new JSONArray().put("IMPORTANT")));
        tools.finishCommand();
        assertTrue(tools.undo());
        assertEquals("source", text(id, NoteColumns.SNIPPET));
        assertEquals(0, number(id, NoteColumns.TAGS));
    }

    public void testChecklistReplacementIsRejected() throws Exception {
        WorkingNote note = saved("√ source 已完成", 0);
        note.setCheckListMode(1);
        assertTrue(note.saveNote());
        AgentTools tools = new AgentTools(resolver);
        tools.beginCommand();
        tools.allowOriginalUpdates(true);
        searchRead(tools, note.getNoteId(), "source");
        assertEquals(
                "CHECKLIST_REPLACE_USE_NEW",
                execute(
                                tools,
                                "update_note",
                                new JSONObject()
                                        .put("id", note.getNoteId())
                                        .put("mode", "replace")
                                        .put("body", "替换"))
                        .getString("error"));
        assertEquals("√ source 已完成", text(note.getNoteId(), NoteColumns.SNIPPET));
    }

    public void testMapRequestCannotCreatePlainTextCopy() throws Exception {
        WorkingNote note = saved("source original", 0);
        AgentTools tools = new AgentTools(resolver);
        tools.beginCommand();
        tools.setDestination(note.getNoteId(), "map");
        searchRead(tools, note.getNoteId(), "source");
        assertEquals(
                "MAP_TOOL_REQUIRED_USE_ORIGINAL",
                execute(
                                tools,
                                "create_note",
                                new JSONObject().put("title", "错误副本").put("body", "提纲"))
                        .getString("error"));
        assertFalse(tools.hasWrites());
        assertEquals("source original", text(note.getNoteId(), NoteColumns.SNIPPET));
    }

    public void testNodeMenuAddsEditsAndUndoesWithoutExternalToolbar() throws Exception {
        WorkingNote note = saved("source 正文", 0);
        note.setMindMap(map().json());
        assertTrue(note.saveNote());
        openHome();
        editor =
                (NoteEditActivity)
                        getInstrumentation()
                                .startActivitySync(
                                        new Intent(target, NoteEditActivity.class)
                                                .setAction(Intent.ACTION_VIEW)
                                                .putExtra(Intent.EXTRA_UID, note.getNoteId())
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        onMain(
                () -> {
                    net.micode.notes.ui.MindMapView canvas =
                            editor.findViewById(R.id.note_mind_map);
                    canvas.editNode("root");
                });
        getInstrumentation().waitForIdleSync();
        SystemClock.sleep(700);
        onMain(() -> editor.findViewById(R.id.mind_map_menu).performClick());
        getInstrumentation().waitForIdleSync();
        SystemClock.sleep(200);
        clickText("添加子分支");
        onMain(
                () -> {
                    android.widget.EditText text = editor.findViewById(R.id.mind_map_node_text);
                    assertTrue(text.hasFocus());
                    WorkingNote current =
                            (WorkingNote) get(editor, NoteEditActivity.class, "mWorkingNote");
                    assertEquals(
                            "Menu must add a node",
                            5,
                            MindMap.parse(current.getMindMap()).nodes().size());
                    assertEquals("新分支", text.getText().toString());
                    text.setText("直接写在节点里");
                    assertTrue(editor.prepareAgent());
                });
        getInstrumentation().waitForIdleSync();
        SystemClock.sleep(500);
        onMain(
                () -> {
                    android.widget.EditText active = editor.findViewById(R.id.mind_map_node_text);
                    android.graphics.Rect visible = new android.graphics.Rect();
                    assertTrue(active.getGlobalVisibleRect(visible));
                    assertTrue("Keyboard must not clip the node editor", visible.height() >= active.getHeight()-1);
                });
        android.graphics.Bitmap shot = getInstrumentation().getUiAutomation().takeScreenshot();
        try (java.io.FileOutputStream file =
                new java.io.FileOutputStream(
                        new java.io.File(target.getCacheDir(), "agent-direct-node-editor.png"))) {
            shot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, file);
        }
        shot.recycle();
        assertEquals(
                5,
                MindMap.parse(WorkingNote.load(context, note.getNoteId()).getMindMap())
                        .nodes()
                        .size());
        onMain(() -> editor.findViewById(R.id.mind_map_menu).performClick());
        clickText("撤销节点修改");
        onMain(
                () -> {
                    assertTrue(editor.prepareAgent());
                    assertEquals(
                            android.view.View.GONE,
                            editor.findViewById(R.id.mind_map_node_text).getVisibility());
                });
        assertFalse(WorkingNote.load(context, note.getNoteId()).getMindMap().contains("直接写在节点里"));
        assertEquals("source 正文", text(note.getNoteId(), NoteColumns.SNIPPET));
    }

    private AccessibilityNodeInfo find(String query, boolean text) {
        long until = SystemClock.uptimeMillis() + 5000;
        while (SystemClock.uptimeMillis() < until) {
            AccessibilityNodeInfo root =
                    getInstrumentation().getUiAutomation().getRootInActiveWindow();
            if (root != null) {
                List<AccessibilityNodeInfo> found =
                        text
                                ? root.findAccessibilityNodeInfosByText(query)
                                : root.findAccessibilityNodeInfosByViewId(query);
                if (!found.isEmpty()) {
                    return found.get(0);
                }
            }
            SystemClock.sleep(50);
        }
        throw new AssertionError("Missing editor control: " + query);
    }

    private void clickText(String text) {
        AccessibilityNodeInfo item = find(text, true);
        // Capture waits for the popup frame before injecting a physical tap on its text bounds.
        getInstrumentation().getUiAutomation().takeScreenshot().recycle();
        if (!item.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            android.graphics.Rect bounds = new android.graphics.Rect();
            item.getBoundsInScreen(bounds);
            long now = SystemClock.uptimeMillis();
            android.view.MotionEvent down =
                    android.view.MotionEvent.obtain(
                            now, now, 0, bounds.centerX(), bounds.centerY(), 0);
            android.view.MotionEvent up =
                    android.view.MotionEvent.obtain(
                            now, now + 40, 1, bounds.centerX(), bounds.centerY(), 0);
            down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            assertTrue(getInstrumentation().getUiAutomation().injectInputEvent(down, true));
            assertTrue(getInstrumentation().getUiAutomation().injectInputEvent(up, true));
            down.recycle();
            up.recycle();
        }
        getInstrumentation().waitForIdleSync();
        SystemClock.sleep(400);
    }

    private void clickId(String id) {
        assertTrue(find(id, false).performAction(AccessibilityNodeInfo.ACTION_CLICK));
        getInstrumentation().waitForIdleSync();
    }
}
