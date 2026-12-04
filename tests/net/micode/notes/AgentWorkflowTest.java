package net.micode.notes;

import android.app.Dialog;
import android.content.ContentUris;
import android.content.ContentValues;
import android.os.SystemClock;
import android.widget.CheckBox;
import android.widget.LinearLayout;

import net.micode.notes.ai.*;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.model.MindMap;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.ui.AgentUi;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashSet;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Deterministic native tool loop with real note transactions; never contacts a model provider. */
public class AgentWorkflowTest extends NoteFeatureTestCase {
    private AgentSession session;
    private Object previousSession;
    private java.util.function.IntConsumer beforeResponse;
    private java.util.Map<String, ?> preferences;
    private final ConcurrentLinkedQueue<JSONObject> replies = new ConcurrentLinkedQueue<>();
    private final java.util.List<String> requests =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        preferences = target.getSharedPreferences("notes_ai", 0).getAll();
        AiSettings.save(target, "https://synthetic.test", "synthetic-personal-credential", true);
        previousSession = get(null, AgentSession.class, "instance");
        set(null, AgentSession.class, "instance", null);
        session = AgentSession.get(target);
        session.models =
                AiModels.parse(
                        "{\"object\":\"list\",\"default_model\":\"fake\",\"data\":[{\"id\":\"fake\",\"name\":\"Fake\",\"selectable\":true}]}");
        session.selectedModel = "fake";
        set(
                session,
                AgentSession.class,
                "clientFactory",
                (java.util.concurrent.Callable<AiClient>)
                        () ->
                                new AiClient() {
                                    @Override
                                    public AiModels listModels(String endpoint, String token) {
                                        return session.models;
                                    }

                                    @Override
                                    public JSONObject agentStep(
                                            String endpoint, String token, JSONObject data) {
                                        requests.add(data.toString());
                                        if (beforeResponse != null)
                                            beforeResponse.accept(requests.size());
                                        JSONObject reply = replies.poll();
                                        if (reply == null) {
                                            throw new AssertionError("Unscripted model call");
                                        }
                                        return reply;
                                    }
                                });
        openHome();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            onMain(session::stop);
            java.util.concurrent.ExecutorService executor =
                    (java.util.concurrent.ExecutorService)
                            get(session, AgentSession.class, "worker");
            executor.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
            super.tearDown();
            executor.shutdownNow();
        } finally {
            set(null, AgentSession.class, "instance", previousSession);
            android.content.SharedPreferences.Editor edit =
                    target.getSharedPreferences("notes_ai", 0).edit().clear();
            for (java.util.Map.Entry<String, ?> item : preferences.entrySet()) {
                if (item.getValue() instanceof String) {
                    edit.putString(item.getKey(), (String) item.getValue());
                } else if (item.getValue() instanceof Boolean) {
                    edit.putBoolean(item.getKey(), (Boolean) item.getValue());
                }
            }
            edit.commit();
        }
    }

    private JSONObject args(String key, Object value) throws Exception {
        return new JSONObject().put(key, value);
    }

    private void tool(String name, JSONObject args) throws Exception {
        replies.add(
                new JSONObject()
                        .put("message", "")
                        .put(
                                "tool_calls",
                                new JSONArray()
                                        .put(
                                                new JSONObject()
                                                        .put(
                                                                "id",
                                                                "call_"
                                                                        + java.util
                                                                                .UUID
                                                                                .randomUUID()
                                                                                .toString())
                                                        .put("type", "function")
                                                        .put(
                                                                "function",
                                                                new JSONObject()
                                                                        .put("name", name)
                                                                        .put(
                                                                                "arguments",
                                                                                args
                                                                                        .toString())))));
    }

    private void done() throws Exception {
        replies.add(new JSONObject().put("message", "已执行并保存。").put("tool_calls", new JSONArray()));
    }

    private JSONObject question(String title, boolean multi) throws Exception {
        return new JSONObject()
                .put("question", title)
                .put("multiple", multi)
                .put(
                        "options",
                        new JSONArray()
                                .put(new JSONObject().put("id", "map").put("label", "思维导图"))
                                .put(new JSONObject().put("id", "text").put("label", "文字提纲")));
    }

    private LinkedHashSet<String> select(String... ids) {
        return new LinkedHashSet<>(java.util.Arrays.asList(ids));
    }

    private void send(String text) {
        onMain(() -> assertTrue(session.send(text)));
        waitFor(() -> !session.running);
    }

    private void answer(String... ids) {
        String id = session.question().callId;
        onMain(() -> assertTrue(session.answer(id, select(ids), "")));
        waitFor(() -> !session.running);
    }

    private long count() {
        try (android.database.Cursor cursor =
                resolver.query(
                        Notes.CONTENT_NOTE_URI,
                        new String[] {NoteColumns.ID},
                        NoteColumns.TYPE + "=? AND " + NoteColumns.ID + ">0",
                        new String[] {String.valueOf(Notes.TYPE_NOTE)},
                        null)) {
            return cursor.getCount();
        }
    }

    private void createMap(long source) throws Exception {
        MindMap map = MindMap.single("原始资料");
        map.add("root", "登录页");
        tool("search_notes", args("query", "source"));
        tool("read_note", args("id", source));
        tool(
                "create_mind_map",
                new JSONObject()
                        .put("title", "结果导图")
                        .put("nodes", new JSONObject(map.json()).getJSONArray("nodes"))
                        .put("source_ids", new JSONArray().put(source)));
        done();
    }

    public void testSingleAndMultipleChoiceValidation() throws Exception {
        AgentSession.Question single = new AgentSession.Question("id", question("格式", false));
        try {
            single.answer(select("map", "text"), "");
            fail();
        } catch (IllegalArgumentException expected) {
        }
        assertEquals(
                2,
                new AgentSession.Question("id", question("章节", true))
                        .answer(select("map", "text"), "")
                        .getJSONArray("selected")
                        .length());
        try {
            single.answer(select("stale"), "");
            fail();
        } catch (IllegalArgumentException expected) {
        }
    }

    public void testQuestionsPauseAndBackReturnsPreviousChoice() throws Exception {
        tool("ask_user", question("第一步", false));
        send("让我一步一步选择");
        assertNotNull(session.question());
        assertEquals(0, count());
        assertEquals(1, requests.size());
        tool("ask_user", question("第二步", true));
        answer("map");
        assertEquals("第二步", session.question().text);
        String stale = session.question().callId;
        onMain(session::back);
        waitFor(() -> !session.running);
        assertEquals("第一步", session.question().text);
        assertFalse(session.answer(stale, select("text"), ""));
        assertEquals(0, count());
    }

    public void testCompletedMapCanReturnToLastChoiceAndRemoveResult() throws Exception {
        long source = saved("source 登录页", 0).getNoteId();
        tool("ask_user", question("第一步", false));
        send("整理source，先选择，另存新便签");
        tool("ask_user", question("第二步", true));
        answer("map");
        createMap(source);
        answer("map", "text");
        long result = session.lastResultId;
        assertTrue(result > 0);
        assertFalse(WorkingNote.load(context, result).getMindMap().isEmpty());
        assertEquals(2, count());
        onMain(session::back);
        waitFor(() -> !session.running);
        assertEquals("第二步", session.question().text);
        assertEquals(1, count());
        assertEquals("source 登录页", text(source, NoteColumns.SNIPPET));
    }

    public void testBackProtectsManuallyEditedResult() throws Exception {
        long source = saved("source", 0).getNoteId();
        tool("ask_user", question("第一步", false));
        send("整理source");
        createMap(source);
        answer("map");
        long result = session.lastResultId;
        ContentValues values = new ContentValues();
        values.put(NoteColumns.TITLE, "用户改名");
        target.getContentResolver()
                .update(
                        ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, result),
                        values,
                        null,
                        null);
        onMain(session::back);
        waitFor(() -> !session.running);
        assertNull(session.question());
        assertEquals(result, session.lastResultId);
        assertEquals("用户改名", text(result, NoteColumns.TITLE));
    }

    public void testReviewedImageTextIsOnlyReadOnToolRequest() throws Exception {
        saved("PRIVATE unrelated source", 0);
        onMain(() -> session.attachInput("课件", "栈是后进先出。"));
        tool("read_input", new JSONObject());
        tool("create_note", new JSONObject().put("title", "识别整理").put("body", "栈是后进先出。"));
        done();
        send("把附加文字保存成便签");
        assertTrue(session.lastResultId > 0);
        assertFalse(requests.get(0).contains("栈是后进先出"));
        assertTrue(requests.get(1).contains("栈是后进先出"));
        for (String request : requests) {
            assertFalse(request.contains("PRIVATE unrelated"));
        }
    }

    public void testQuestionsAfterWritesAreRejectedWithoutFakeSelection() throws Exception {
        tool("create_note", new JSONObject().put("title", "结果").put("body", "内容"));
        tool("ask_user", question("不能写入后再提问", false));
        done();
        send("创建结果");
        assertNull(session.question());
        assertTrue(requests.get(2).contains("QUESTIONS_BEFORE_WRITES"));
        assertEquals(1, count());
        onMain(session::undo);
        waitFor(() -> !session.running);
        assertEquals(0, count());
    }

    public void testUnifiedWindowRendersChoicesAndSelectionButtons() throws Exception {
        onMain(
                () ->
                        home.getWindow()
                                .getDecorView()
                                .findViewById(R.id.agent_avatar)
                                .performClick());
        tool("ask_user", question("选择格式", false));
        send("分步执行");
        AgentUi.Host host =
                (AgentUi.Host) home.getFragmentManager().findFragmentByTag("notes_agent_host");
        Dialog panel = (Dialog) get(host, AgentUi.Host.class, "dialog");
        waitFor(() -> panel.findViewById(R.id.agent_continue) != null);
        tool("ask_user", question("选择章节", true));
        onMain(
                () -> {
                    LinearLayout choices = panel.findViewById(R.id.agent_choices);
                    CheckBox first = (CheckBox) choices.getChildAt(1),
                            second = (CheckBox) choices.getChildAt(2);
                    first.performClick();
                    second.performClick();
                    assertFalse(first.isChecked());
                    assertTrue(second.isChecked());
                    panel.findViewById(R.id.agent_continue).performClick();
                });
        waitFor(() -> !session.running);
        assertTrue(session.question().multiple);
        onMain(() -> panel.findViewById(R.id.agent_previous).performClick());
        waitFor(() -> !session.running);
        assertEquals("选择格式", session.question().text);
        onMain(
                () -> {
                    assertTrue(panel.findViewById(R.id.agent_stop).isEnabled());
                    panel.findViewById(R.id.agent_stop).performClick();
                });
        assertNull(session.question());
    }

    public void testLocalImageOcrReviewAndAgentSaveShareOneWindow() throws Exception {
        android.test.mock.MockContentResolver imagesResolver =
                new android.test.mock.MockContentResolver(target);
        android.content.Context images =
                new android.content.ContextWrapper(target) {
                    @Override
                    public android.content.ContentResolver getContentResolver() {
                        return imagesResolver;
                    }
                };
        OcrTestProvider fixture = new OcrTestProvider();
        android.content.pm.ProviderInfo info = new android.content.pm.ProviderInfo();
        info.authority = "net.micode.notes.test.ocr";
        fixture.attachInfo(images, info);
        imagesResolver.addProvider(info.authority, fixture);
        onMain(
                () ->
                        home.getWindow()
                                .getDecorView()
                                .findViewById(R.id.agent_avatar)
                                .performClick());
        AgentUi.Host host =
                (AgentUi.Host) home.getFragmentManager().findFragmentByTag("notes_agent_host");
        net.micode.notes.ocr.OcrController ocr =
                (net.micode.notes.ocr.OcrController) get(host, AgentUi.Host.class, "ocr");
        onMain(
                () -> {
                    set(ocr, net.micode.notes.ocr.OcrController.class, "mContext", images);
                    ocr.load(OcrTestProvider.image("chinese.png"));
                });
        long until = SystemClock.uptimeMillis() + 20000;
        while (SystemClock.uptimeMillis() < until
                && (ocr.isBusy() || ocr.getResult() == null || ocr.getResult().isEmpty())) {
            SystemClock.sleep(100);
        }
        assertNotNull(ocr.getResult());
        assertTrue(ocr.getResult(), ocr.getResult().contains("学习"));
        assertEquals(0, count());
        Dialog panel = (Dialog) get(host, AgentUi.Host.class, "dialog");
        onMain(() -> panel.findViewById(R.id.agent_ocr_use).performClick());
        assertTrue(session.attachedText().contains("学习"));
        tool("read_input", new JSONObject());
        MindMap map = MindMap.single("课程笔记");
        map.add("root", "学习计划 2026");
        tool(
                "create_mind_map",
                new JSONObject()
                        .put("title", "图片导图")
                        .put("nodes", new JSONObject(map.json()).getJSONArray("nodes")));
        done();
        send("把识别文字保存为导图");
        assertEquals(1, count());
        assertTrue(WorkingNote.load(context, session.lastResultId).getContent().contains("学习计划"));
        onMain(session::undo);
        waitFor(() -> !session.running);
        assertEquals(0, count());
    }

    public void testDirectOcrTextSaveAndUndoWorkWithAiDisabled() throws Exception {
        target.getSharedPreferences("notes_ai", 0).edit().putBoolean("enabled", false).commit();
        StringBuilder source = new StringBuilder("离线识别结果");
        while (source.length() < 60000) {
            source.append('文');
        }
        String body = source.toString();
        onMain(() -> assertTrue(session.saveRecognizedNote("本地图片文字", body)));
        waitFor(() -> !session.running);
        assertEquals(0, requests.size());
        assertEquals(body, text(session.lastResultId, NoteColumns.SNIPPET));
        onMain(session::undo);
        waitFor(() -> !session.running);
        assertEquals(0, count());
        assertEquals(0, requests.size());
    }

    public void testBacktrackCanRefreshPreviouslyReadSourcesAndContinueAfterLongPlanning()
            throws Exception {
        long source = saved("source original", 0).getNoteId();
        tool("search_notes", args("query", "source"));
        for (int i = 0; i < 4; i++) {
            tool("read_note", args("id", source));
        }
        tool("ask_user", question("选择输出", false));
        send("选择后生成导图");
        MindMap map = MindMap.single("结果");
        JSONObject output =
                new JSONObject()
                        .put("title", "重选导图")
                        .put("nodes", new JSONObject(map.json()).getJSONArray("nodes"))
                        .put("source_ids", new JSONArray().put(source));
        tool("create_mind_map", output);
        done();
        answer("map");
        assertTrue(session.lastResultId > 0);
        onMain(session::back);
        waitFor(() -> !session.running);
        assertNotNull(session.question());
        tool("create_mind_map", output);
        tool("read_note", args("id", source));
        tool("create_mind_map", output);
        done();
        answer("map");
        assertTrue(session.lastResultId > 0);
        assertFalse(WorkingNote.load(context, session.lastResultId).getMindMap().isEmpty());
        assertEquals("source original", text(source, NoteColumns.SNIPPET));
        assertEquals(12, requests.size());
    }

    public void testOriginalWriteConsentFromChoiceIsRevokedWhenBacktracking() throws Exception {
        long source = saved("source original", 0).getNoteId();
        JSONObject choice =
                new JSONObject()
                        .put("question", "保存方式")
                        .put(
                                "options",
                                new JSONArray()
                                        .put(
                                                new JSONObject()
                                                        .put("id", "map")
                                                        .put("label", "替换原便签"))
                                        .put(
                                                new JSONObject()
                                                        .put("id", "text")
                                                        .put("label", "不修改原文")));
        tool("ask_user", choice);
        send("让我选择保存方式再整理source");
        tool("search_notes", args("query", "source"));
        tool("read_note", args("id", source));
        tool(
                "update_note",
                new JSONObject().put("id", source).put("mode", "replace").put("body", "已整理"));
        done();
        onMain(() -> assertTrue(session.permitOriginalAnswer(session.question().callId)));
        answer("map");
        assertNotNull(session.proposal());
        assertEquals("source original", text(source, NoteColumns.SNIPPET));
        answer("apply");
        assertEquals(source, session.lastResultId);
        assertEquals("已整理", text(source, NoteColumns.SNIPPET));
        onMain(session::back);
        waitFor(() -> !session.running);
        assertNotNull(session.question());
        assertEquals("source original", text(source, NoteColumns.SNIPPET));
        tool("search_notes", args("query", "source"));
        tool("read_note", args("id", source));
        tool(
                "update_note",
                new JSONObject().put("id", source).put("mode", "replace").put("body", "不应执行"));
        done();
        answer("text");
        assertEquals("source original", text(source, NoteColumns.SNIPPET));
        assertNull(session.proposal());
    }

    private void openSourceEditor(long id) throws Exception {
        editor =
                (net.micode.notes.ui.NoteEditActivity)
                        getInstrumentation()
                                .startActivitySync(
                                        new android.content.Intent(
                                                        target,
                                                        net.micode.notes.ui.NoteEditActivity.class)
                                                .setAction(android.content.Intent.ACTION_VIEW)
                                                .putExtra(android.content.Intent.EXTRA_UID, id)
                                                .addFlags(
                                                        android.content.Intent
                                                                .FLAG_ACTIVITY_NEW_TASK));
    }

    private String currentContext(long id) throws Exception {
        return new JSONObject()
                .put("id", id)
                .put("title", "source")
                .put("destination", "map")
                .toString();
    }

    public void testCurrentEditorMapStaysInPlaceAndUndoRefreshes() throws Exception {
        long source = saved("source original", 0).getNoteId();
        openSourceEditor(source);
        onMain(
                () ->
                        ((android.widget.EditText) editor.findViewById(R.id.note_edit_view))
                                .setText("source unsaved draft"));
        createMap(source);
        String location = currentContext(source);
        onMain(() -> assertTrue(session.send("生成思维导图", location)));
        waitFor(() -> !session.running);
        assertEquals(1, count());
        assertEquals(source, session.lastResultId);
        assertEquals("source unsaved draft", text(source, NoteColumns.SNIPPET));
        onMain(
                () -> {
                    assertEquals(
                            android.view.View.VISIBLE,
                            editor.findViewById(R.id.mind_map_section).getVisibility());
                    assertNotNull(editor.findViewById(R.id.mind_map_node_text));
                });
        onMain(session::undo);
        waitFor(() -> !session.running);
        assertEquals(1, count());
        assertEquals("source unsaved draft", text(source, NoteColumns.SNIPPET));
        assertEquals("", WorkingNote.load(context, source).getMindMap());
        onMain(
                () ->
                        assertEquals(
                                android.view.View.GONE,
                                editor.findViewById(R.id.mind_map_section).getVisibility()));
    }

    public void testTypingDuringGenerationBlocksStaleMapWrite() throws Exception {
        long source = saved("source original", 0).getNoteId();
        openSourceEditor(source);
        createMap(source);
        beforeResponse =
                step -> {
                    if (step == 3)
                        onMain(
                                () ->
                                        ((android.widget.EditText)
                                                        editor.findViewById(R.id.note_edit_view))
                                                .setText("source typed during generation"));
                };
        String location = currentContext(source);
        onMain(() -> assertTrue(session.send("生成思维导图", location)));
        waitFor(() -> !session.running);
        assertEquals(1, count());
        assertEquals(0, session.undoDepth());
        assertEquals("source typed during generation", text(source, NoteColumns.SNIPPET));
        assertEquals("", WorkingNote.load(context, source).getMindMap());
    }

    public void testEditorManualChangePreventsAgentUndo() throws Exception {
        long source = saved("source original", 0).getNoteId();
        openSourceEditor(source);
        createMap(source);
        String location = currentContext(source);
        onMain(() -> assertTrue(session.send("生成思维导图", location)));
        waitFor(() -> !session.running);
        assertEquals(source, session.lastResultId);
        onMain(
                () -> {
                    ((net.micode.notes.ui.MindMapView) editor.findViewById(R.id.note_mind_map))
                            .editNode("root");
                    ((android.widget.EditText) editor.findViewById(R.id.mind_map_node_text))
                            .setText("用户手动修改");
                    session.undo();
                });
        waitFor(() -> !session.running);
        assertEquals(1, session.undoDepth());
        assertEquals(
                "用户手动修改",
                MindMap.parse(WorkingNote.load(context, source).getMindMap()).root().text);
        assertEquals("source original", text(source, NoteColumns.SNIPPET));
    }

    private android.app.Dialog editorPanel() {
        Object host = editor.getFragmentManager().findFragmentByTag("notes_agent_host");
        return (android.app.Dialog) get(host, AgentUi.Host.class, "dialog");
    }

    public void testNativeSummaryDefaultAppendsWithoutNewNote() throws Exception {
        long source = saved("source original", 0).getNoteId();
        openSourceEditor(source);
        tool("read_note", args("id", source));
        tool(
                "update_note",
                new JSONObject().put("id", source).put("mode", "append").put("body", "摘要：原文重点"));
        done();
        onMain(
                () -> {
                    AgentUi.toggle(editor);
                    android.app.Dialog panel = editorPanel();
                    ((android.widget.EditText) panel.findViewById(R.id.agent_input))
                            .setText("为当前便签生成摘要");
                    panel.findViewById(R.id.agent_send).performClick();
                });
        waitFor(() -> !session.running);
        assertEquals(1, count());
        assertEquals(source, session.lastResultId);
        assertEquals("source original\n\n摘要：原文重点", text(source, NoteColumns.SNIPPET));
        assertTrue(session.destinationLabel().contains("追加"));
    }

    public void testNativeExplicitNewOverrideKeepsCurrentNote() throws Exception {
        long source = saved("source original", 0).getNoteId();
        openSourceEditor(source);
        createMap(source);
        onMain(
                () -> {
                    AgentUi.toggle(editor);
                    Object host = editor.getFragmentManager().findFragmentByTag("notes_agent_host");
                    set(host, AgentUi.Host.class, "destinationOverride", "new");
                    android.app.Dialog panel = editorPanel();
                    ((android.widget.EditText) panel.findViewById(R.id.agent_input))
                            .setText("为当前便签生成思维导图");
                    panel.findViewById(R.id.agent_send).performClick();
                });
        waitFor(() -> !session.running);
        assertEquals(2, count());
        assertTrue(session.lastResultId != source);
        assertEquals("", WorkingNote.load(context, source).getMindMap());
        assertEquals("source original", text(source, NoteColumns.SNIPPET));
    }

    public void testNativeChecklistOrganizeWaitsForLocationChoice() throws Exception {
        WorkingNote note = saved("√ source done\n□ source next\n", 0);
        note.setCheckListMode(1);
        assertTrue(note.saveNote());
        long source = note.getNoteId();
        openSourceEditor(source);
        tool("read_note", args("id", source));
        tool(
                "create_note",
                new JSONObject()
                        .put("title", "整理结果")
                        .put("body", "原事项提纲")
                        .put("source_ids", new JSONArray().put(source)));
        done();
        onMain(
                () -> {
                    AgentUi.toggle(editor);
                    android.app.Dialog panel = editorPanel();
                    ((android.widget.EditText) panel.findViewById(R.id.agent_input))
                            .setText("整理当前便签");
                    panel.findViewById(R.id.agent_send).performClick();
                });
        getInstrumentation().waitForIdleSync();
        assertEquals(0, requests.size());
        assertEquals(1, count());
        waitFor(
                () -> {
                    android.view.accessibility.AccessibilityNodeInfo current =
                            getInstrumentation().getUiAutomation().getRootInActiveWindow();
                    return current != null
                            && !current.findAccessibilityNodeInfosByViewId("android:id/button3")
                                    .isEmpty();
                });
        android.view.accessibility.AccessibilityNodeInfo root =
                getInstrumentation().getUiAutomation().getRootInActiveWindow();
        assertTrue(
                root.findAccessibilityNodeInfosByViewId("android:id/button3")
                        .get(0)
                        .performAction(
                                android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK));
        waitFor(() -> !session.running);
        assertEquals(2, count());
        assertTrue(session.lastResultId != source);
        assertEquals(note.getContent(), text(source, NoteColumns.SNIPPET));
        assertTrue(session.destinationLabel().contains("另存"));
    }

    public void testHomeSingleSourceMapUpdatesOriginalEvenIfModelCreates() throws Exception {
        long source = saved("source original", 0).getNoteId();
        createMap(source);
        send("把source生成思维导图");
        assertEquals(source, session.lastResultId);
        assertEquals(1, count());
        assertFalse(WorkingNote.load(context, source).getMindMap().isEmpty());
        assertEquals("source original", text(source, NoteColumns.SNIPPET));
        onMain(session::undo);
        waitFor(() -> !session.running);
        assertEquals(1, count());
        assertEquals("", WorkingNote.load(context, source).getMindMap());
    }

    public void testCurrentSourceWinsOverOldOcrAttachment() throws Exception {
        long source = saved("source original", 0).getNoteId();
        openSourceEditor(source);
        onMain(() -> session.attachInput("旧图片", "不应参与本次任务的旧识别文字"));
        createMap(source);
        String location = currentContext(source);
        onMain(() -> assertTrue(session.send("生成思维导图", location)));
        waitFor(() -> !session.running);
        assertEquals(1, count());
        assertEquals(source, session.lastResultId);
        assertFalse(requests.get(0).contains("不应参与本次任务的旧识别文字"));
        assertFalse(requests.get(0).contains("使用read_input获取"));
    }

    public void testFormatLabelCannotSilentlySwitchMapDestination() throws Exception {
        long source = saved("source original", 0).getNoteId();
        JSONObject q = question("选择输出格式", false);
        q.getJSONArray("options").getJSONObject(0).put("label", "思维导图（新便签）");
        tool("ask_user", q);
        send("把source生成思维导图，先选择格式");
        createMap(source);
        answer("map");
        assertEquals(source, session.lastResultId);
        assertEquals(1, count());
        assertEquals("source original", text(source, NoteColumns.SNIPPET));
    }

    public void testHomeSummaryDefaultCannotCreateCopy() throws Exception {
        long source = saved("source original", 0).getNoteId();
        tool("search_notes", args("query", "source"));
        tool("read_note", args("id", source));
        tool(
                "create_note",
                new JSONObject()
                        .put("title", "不该创建副本")
                        .put("body", "摘要")
                        .put("source_ids", new JSONArray().put(source)));
        done();
        onMain(() -> session.permitNextOriginalUpdate());
        send("给source生成摘要");
        assertEquals(1, count());
        assertEquals(source, session.lastResultId);
        assertEquals("source original\n\n摘要", text(source, NoteColumns.SNIPPET));
    }

    private void proposeBody(long id, String text) throws Exception {
        tool("search_notes", args("query", "source"));
        tool("read_note", args("id", id));
        tool(
                "update_note",
                new JSONObject().put("id", id).put("mode", "replace").put("body", text));
        send("修改source正文，先给参考版");
    }

    public void testReferenceDoesNotWriteUntilAdopted() throws Exception {
        long id = saved("source original", 0).getNoteId();
        proposeBody(id, "参考修改");
        assertNotNull(session.proposal());
        assertEquals("参考修改", session.proposal().afterText);
        assertEquals("source original", text(id, NoteColumns.SNIPPET));
        done();
        answer("apply");
        assertEquals(id, session.lastResultId);
        assertEquals("参考修改", text(id, NoteColumns.SNIPPET));
        onMain(session::undo);
        waitFor(() -> !session.running);
        assertEquals("source original", text(id, NoteColumns.SNIPPET));
    }

    public void testReferenceCanCancelOrSaveCopy() throws Exception {
        long id = saved("source original", 0).getNoteId();
        proposeBody(id, "参考修改");
        answer("cancel");
        assertEquals(1, count());
        assertEquals("source original", text(id, NoteColumns.SNIPPET));
        proposeBody(id, "另一版");
        done();
        answer("save_new");
        assertEquals(2, count());
        assertTrue(session.lastResultId != id);
        assertEquals("source original", text(id, NoteColumns.SNIPPET));
    }

    public void testDeleteRestoreAndUndoPreserveNote() throws Exception {
        long id = saved("source original", 0).getNoteId();
        tool("search_notes", args("query", "source"));
        tool("read_note", args("id", id));
        tool("delete_note", args("id", id));
        send("删除source便签");
        assertNotNull(session.proposal());
        assertEquals(0, number(id, NoteColumns.RECYCLED_DATE));
        done();
        answer("apply");
        assertTrue(number(id, NoteColumns.RECYCLED_DATE) > 0);
        assertEquals("source original", text(id, NoteColumns.SNIPPET));
        assertEquals(0, session.lastResultId);
        tool("list_recycled", args("query", "source"));
        tool("read_note", args("id", id));
        tool("restore_note", args("id", id));
        send("恢复source便签");
        done();
        answer("apply");
        assertEquals(0, number(id, NoteColumns.RECYCLED_DATE));
        onMain(session::undo);
        waitFor(() -> !session.running);
        assertTrue(number(id, NoteColumns.RECYCLED_DATE) > 0);
        onMain(session::undo);
        waitFor(() -> !session.running);
        assertEquals(0, number(id, NoteColumns.RECYCLED_DATE));
    }

    public void testPropertiesRenamePinTagsFolderAndColorUndo() throws Exception {
        long id = saved("source original", 0).getNoteId(), folder = folder("资料", 0);
        tool("list_folders", new JSONObject());
        tool("search_notes", args("query", "source"));
        tool("read_note", args("id", id));
        tool(
                "set_note_properties",
                new JSONObject()
                        .put("id", id)
                        .put("title", "新标题")
                        .put("pinned", true)
                        .put("tags", new JSONArray().put("WORK"))
                        .put("folder_id", folder)
                        .put("color", "blue"));
        send("将source改名置顶并移到资料文件夹");
        done();
        answer("apply");
        assertEquals("新标题", text(id, NoteColumns.TITLE));
        assertEquals(1, number(id, NoteColumns.PINNED));
        assertEquals(folder, number(id, NoteColumns.PARENT_ID));
        assertEquals(1, number(id, NoteColumns.BG_COLOR_ID));
        assertEquals("source original", text(id, NoteColumns.SNIPPET));
        onMain(session::undo);
        waitFor(() -> !session.running);
        assertEquals(0, number(id, NoteColumns.PINNED));
        assertEquals(0, number(id, NoteColumns.PARENT_ID));
        assertEquals(0, number(id, NoteColumns.TAGS));
    }

    public void testChecklistItemEditKeepsOtherCompletedItems() throws Exception {
        WorkingNote note = saved("√ source done\n□ source next\n", 0);
        note.setCheckListMode(1);
        assertTrue(note.saveNote());
        long id = note.getNoteId();
        tool("search_notes", args("query", "source"));
        tool("read_note", args("id", id));
        tool(
                "edit_checklist_item",
                new JSONObject().put("id", id).put("line", 2).put("checked", true));
        send("把source第二项勾选完成");
        done();
        answer("apply");
        assertEquals("√ source done\n√ source next\n", text(id, NoteColumns.SNIPPET));
        onMain(session::undo);
        waitFor(() -> !session.running);
        assertEquals(note.getContent(), text(id, NoteColumns.SNIPPET));
    }

    public void testExactTextEditAndAttachmentReferenceRemoval() throws Exception {
        WorkingNote note = saved("source original 保留其余内容", 0);
        long id = note.getNoteId();
        note.setAttachments(
                net.micode.notes.model.NoteAttachments.encode(
                        java.util.Collections.singletonList(
                                new net.micode.notes.model.NoteAttachments.Entry(
                                        android.net.Uri.parse("content://synthetic/private-file"),
                                        "资料.pdf",
                                        "application/pdf"))));
        assertTrue(note.saveNote());
        tool("search_notes", args("query", "source"));
        tool("read_note", args("id", id));
        tool(
                "edit_note_text",
                new JSONObject()
                        .put("id", id)
                        .put("find", "original")
                        .put("replacement", "modified"));
        send("只修改source的original一词");
        done();
        answer("apply");
        assertEquals("source modified 保留其余内容", text(id, NoteColumns.SNIPPET));
        tool("search_notes", args("query", "source"));
        tool("read_note", args("id", id));
        tool("remove_attachment", new JSONObject().put("id", id).put("index", 1));
        send("移除source的附件关联");
        done();
        answer("apply");
        assertEquals("[]", text(id, NoteColumns.ATTACHMENTS));
        assertFalse(requests.toString().contains("content://synthetic/private-file"));
        onMain(session::undo);
        waitFor(() -> !session.running);
        assertTrue(text(id, NoteColumns.ATTACHMENTS).contains("资料.pdf"));
    }

    public void testEditorChangeAfterPreviewPreventsAdoption() throws Exception {
        long id = saved("source original", 0).getNoteId();
        openSourceEditor(id);
        proposeBody(id, "模型参考");
        onMain(
                () ->
                        ((android.widget.EditText) editor.findViewById(R.id.note_edit_view))
                                .setText("source 用户随后输入"));
        done();
        answer("apply");
        assertEquals("source 用户随后输入", text(id, NoteColumns.SNIPPET));
        assertEquals(0, session.undoDepth());
    }

    public void testReferenceCanBeRevisedWithoutWriting() throws Exception {
        long id = saved("source original", 0).getNoteId();
        proposeBody(id, "初稿");
        tool("read_note", args("id", id));
        tool(
                "update_note",
                new JSONObject().put("id", id).put("mode", "replace").put("body", "调整后的参考版"));
        String question = session.question().callId;
        onMain(
                () ->
                        assertTrue(
                                session.answer(
                                        question, new java.util.LinkedHashSet<>(), "再精简一点")));
        waitFor(() -> !session.running);
        assertEquals("调整后的参考版", session.proposal().afterText);
        assertEquals("source original", text(id, NoteColumns.SNIPPET));
        answer("cancel");
        assertEquals(0, session.undoDepth());
    }

    public void testPartialEditPreservesUnseenLongNoteText() throws Exception {
        String original = new String(new char[4000]).replace('\0', '文') + "target SECRETTAIL";
        long id = saved(original, 0).getNoteId();
        tool("search_notes", args("query", "target"));
        tool("read_note", args("id", id));
        tool(
                "edit_note_text",
                new JSONObject().put("id", id).put("find", "target").put("replacement", "changed"));
        send("只把target改为changed");
        assertNotNull(session.proposal());
        assertTrue(session.proposal().afterText.endsWith("changed SECRETTAIL"));
        done();
        answer("apply");
        assertEquals(original.replace("target", "changed"), text(id, NoteColumns.SNIPPET));
        assertFalse(requests.toString().contains("SECRETTAIL"));
    }

    public void testDeleteCurrentEditorKeepsDraftInRecycleBin() throws Exception {
        long id = saved("source original", 0).getNoteId();
        openSourceEditor(id);
        onMain(
                () ->
                        ((android.widget.EditText) editor.findViewById(R.id.note_edit_view))
                                .setText("source draft"));
        tool("search_notes", args("query", "source"));
        tool("read_note", args("id", id));
        tool("delete_note", args("id", id));
        send("删除source便签");
        assertNotNull(session.proposal());
        done();
        answer("apply");
        assertTrue(editor.isFinishing());
        assertTrue(number(id, NoteColumns.RECYCLED_DATE) > 0);
        assertEquals("source draft", text(id, NoteColumns.SNIPPET));
        onMain(session::undo);
        waitFor(() -> !session.running);
        assertEquals(0, number(id, NoteColumns.RECYCLED_DATE));
        assertEquals("source draft", text(id, NoteColumns.SNIPPET));
    }
    public void testReferenceCardShowsCandidateBeforeApplying() throws Exception {
        long id=saved("source original",0).getNoteId();onMain(()->AgentUi.toggle(home));proposeBody(id,"正文参考内容，原文暂不改动。");
        getInstrumentation().waitForIdleSync();SystemClock.sleep(500);
        onMain(()->{
            Object host=home.getFragmentManager().findFragmentByTag("notes_agent_host");android.app.Dialog panel=(android.app.Dialog)get(host,AgentUi.Host.class,"dialog");
            android.widget.LinearLayout choices=panel.findViewById(R.id.agent_choices);
            assertEquals("正文参考内容，原文暂不改动。",((android.widget.TextView)choices.getChildAt(2)).getText().toString());
            assertEquals("source original",text(id,NoteColumns.SNIPPET));
        });
        android.graphics.Bitmap image=getInstrumentation().getUiAutomation().takeScreenshot();
        try(java.io.FileOutputStream out=new java.io.FileOutputStream(new java.io.File(target.getCacheDir(),"agent-manager-reference-final.png"))){image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);}image.recycle();
        done();onMain(()->{
            Object host=home.getFragmentManager().findFragmentByTag("notes_agent_host");android.app.Dialog panel=(android.app.Dialog)get(host,AgentUi.Host.class,"dialog");
            android.widget.LinearLayout choices=panel.findViewById(R.id.agent_choices);choices.getChildAt(3).performClick();
        });waitFor(()->!session.running);assertEquals("正文参考内容，原文暂不改动。",text(id,NoteColumns.SNIPPET));
    }

}
