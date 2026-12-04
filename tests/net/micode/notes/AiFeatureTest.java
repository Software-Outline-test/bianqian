package net.micode.notes;

import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.os.SystemClock;
import android.widget.CheckBox;
import android.widget.EditText;
import net.micode.notes.ai.*;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.Notes.TextNote;
import net.micode.notes.model.NoteEditSession;
import net.micode.notes.model.NoteTags;
import net.micode.notes.model.RecycleBin;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.ui.AiPreviewActivity;
import net.micode.notes.ui.NoteEditActivity;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Real SQLite/editor integration; all AI outputs and transport are synthetic. */
public class AiFeatureTest extends NoteFeatureTestCase {
    private AiPreviewActivity preview;
    private java.util.Map<String, ?> originalAiPreferences;
    @Override protected void setUp() throws Exception {
        super.setUp();
        android.content.SharedPreferences prefs = target.getSharedPreferences("notes_ai", 0);
        originalAiPreferences = prefs.getAll();
        // Never auto-discover against a user's configured gateway during synthetic UI tests.
        prefs.edit().putBoolean("enabled", false).commit();
    }
    @Override protected void tearDown() throws Exception {
        try {
            onMain(() -> { if (preview != null) { preview.finish(); } });
            super.tearDown();
        } finally {
            android.content.SharedPreferences.Editor edit = target.getSharedPreferences("notes_ai", 0).edit().clear();
            if (originalAiPreferences != null) {
                for (java.util.Map.Entry<String, ?> entry : originalAiPreferences.entrySet()) {
                    if (entry.getValue() instanceof String) { edit.putString(entry.getKey(), (String) entry.getValue()); }
                    if (entry.getValue() instanceof Boolean) { edit.putBoolean(entry.getKey(), (Boolean) entry.getValue()); }
                }
            }
            edit.commit();
        }
    }
    private AiRequest request(String operation) {
        return new AiRequest("讨论", "小王周五完成登录页", false, operation, "meeting", "zh-CN");
    }
    private JSONObject response(AiRequest request) throws JSONException {
        return new JSONObject().put("request_id", request.id).put("schema_version", 1)
                .put("title", "讨论记录").put("body", "整理后的正文").put("summary", "摘要")
                .put("suggested_tags", new JSONArray().put("WORK")).put("tasks", new JSONArray()).put("warnings", new JSONArray());
    }
    private AiSessionStore.Session snapshot(WorkingNote note) {
        return new AiSessionStore.Session(note.getTitle(), note.getContent(), note.getCheckListMode() == TextNote.MODE_CHECK_LIST,
                note.getNoteId(), AiResultApplier.version(resolver, note.getNoteId()), note.getFolderId(), note.getTags());
    }
    private void launchEditor(long id) {
        openHome();
        editor = (NoteEditActivity) getInstrumentation().startActivitySync(new Intent(target, NoteEditActivity.class)
                .setAction(Intent.ACTION_VIEW).putExtra(Intent.EXTRA_UID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    public void testRequestUsesUnicodeCodepointLimitAndRejectsBlank() {
        StringBuilder emoji = new StringBuilder();
        for (int i = 0; i < 12000; i++) { emoji.append("😀"); }
        new AiRequest("", emoji.toString(), false, "organize", "general", "zh-CN");
        try { new AiRequest("", emoji + "x", false, "organize", "general", "zh-CN"); fail(); }
        catch (IllegalArgumentException expected) { }
        try { new AiRequest("", "  ", false, "organize", "general", "zh-CN"); fail(); }
        catch (IllegalArgumentException expected) { }
    }

    public void testStrictResultRejectsMismatchedIdentityAndTags() throws Exception {
        AiRequest input = request("organize");
        assertEquals(NoteTags.WORK, AiResultValidator.parse(response(input).toString(), input).tags);
        JSONObject wrong = response(input).put("request_id", "other");
        try { AiResultValidator.parse(wrong.toString(), input); fail(); } catch (JSONException expected) { }
        wrong = response(input).put("suggested_tags", new JSONArray().put("CUSTOM"));
        try { AiResultValidator.parse(wrong.toString(), input); fail(); } catch (JSONException expected) { }
        wrong = response(input).put("schema_version", "1");
        try { AiResultValidator.parse(wrong.toString(), input); fail(); } catch (JSONException expected) { }
    }

    public void testModelsUseDynamicIdentitiesAndPreservePreferredSelection() throws Exception {
        AiModels models = AiModels.parse("{\"object\":\"list\",\"default_model\":\"model-a\",\"data\":["
                + "{\"id\":\"audio-only\",\"name\":\"Audio\",\"selectable\":false},"
                + "{\"id\":\"model-a\",\"name\":\"Text A\",\"selectable\":true},"
                + "{\"id\":\"future-model-z\",\"name\":\"New Text\",\"selectable\":true}]}");
        assertEquals(3, models.models.size()); assertFalse(models.models.get(0).selectable);
        assertEquals(2, models.indexOf("future-model-z")); assertEquals(1, models.indexOf("removed-model"));
        AiRequest selected = new AiRequest("", "测试文字", false, "organize", "general", "zh-CN", "future-model-z");
        assertEquals("future-model-z", selected.json().getString("model"));
        assertFalse(selected.json().getJSONObject("source").has("model"));
    }

    public void testEmptyAndMalformedModelListsCannotSelectInventedModels() throws Exception {
        AiModels empty = AiModels.parse("{\"object\":\"list\",\"default_model\":null,\"data\":[]}");
        assertEquals(-1, empty.indexOf("deepseek-anything"));
        try {
            AiModels.parse("{\"object\":\"list\",\"default_model\":\"absent\",\"data\":[]}"); fail();
        } catch (JSONException expected) { }
        try {
            AiModels.parse("{\"object\":\"list\",\"default_model\":null,\"data\":["
                    + "{\"id\":\"same\",\"name\":\"A\",\"selectable\":true},"
                    + "{\"id\":\"same\",\"name\":\"B\",\"selectable\":true}]}"); fail();
        } catch (JSONException expected) { }
    }

    public void testPreviewModelPickerRestoresSelectionAcrossRecreation() throws Exception {
        WorkingNote note = saved("模型切换测试原文", 0); openHome();
        AiSessionStore.Session source = snapshot(note); AiSessionStore.put(source);
        preview = (AiPreviewActivity) getInstrumentation().startActivitySync(new Intent(target, AiPreviewActivity.class)
                .putExtra(AiSessionStore.EXTRA_SESSION, source.token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        AiModels models = AiModels.parse("{\"object\":\"list\",\"default_model\":\"text-a\",\"data\":["
                + "{\"id\":\"text-a\",\"name\":\"Text A\",\"selectable\":true},"
                + "{\"id\":\"text-b\",\"name\":\"Text B\",\"selectable\":true}]}");
        onMain(() -> {
            AiController controller = (AiController) preview.getFragmentManager().findFragmentByTag("ai_controller");
            controller.models = models; controller.selectedModel = "text-b"; preview.onAiChanged();
            assertEquals(1, ((android.widget.Spinner) preview.findViewById(R.id.ai_model)).getSelectedItemPosition());
        });
        android.app.Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(AiPreviewActivity.class.getName(), null, false);
        try {
            onMain(() -> preview.recreate());
            preview = (AiPreviewActivity) getInstrumentation().waitForMonitorWithTimeout(monitor, 6000); assertNotNull(preview);
            onMain(() -> {
                assertEquals(1, ((android.widget.Spinner) preview.findViewById(R.id.ai_model)).getSelectedItemPosition());
                AiController controller = (AiController) preview.getFragmentManager().findFragmentByTag("ai_controller");
                assertEquals("text-b", controller.selectedModel); preview.onBackPressed();
            });
        } finally { getInstrumentation().removeMonitor(monitor); }
        assertEquals("模型切换测试原文", WorkingNote.load(context, note.getNoteId()).getContent());
    }

    public void testTasksRequireGroundedQuoteOwnerAndTime() throws Exception {
        AiRequest input = request("extract_tasks");
        JSONObject task = new JSONObject().put("text", "完成登录页").put("owner", JSONObject.NULL)
                .put("due_text", JSONObject.NULL).put("source_quote", "完成登录页");
        JSONObject output = response(input).put("body", "").put("tasks", new JSONArray().put(task));
        assertNull(AiResultValidator.parse(output.toString(), input).tasks.get(0).owner);
        task.put("owner", "小李");
        try { AiResultValidator.parse(output.toString(), input); fail(); } catch (JSONException expected) { }
        task.put("owner", JSONObject.NULL).put("source_quote", "不存在");
        try { AiResultValidator.parse(output.toString(), input); fail(); } catch (JSONException expected) { }
    }

    public void testResultRejectsMissingSummaryAndUnknownFields() throws Exception {
        AiRequest input = request("summarize");
        try { AiResultValidator.parse(response(input).put("summary", " ").toString(), input); fail(); }
        catch (JSONException expected) { }
        input = request("organize");
        try { AiResultValidator.parse(response(input).put("unknown", "field").toString(), input); fail(); }
        catch (JSONException expected) { }
    }

    public void testSnapshotRejectsChangedRecycledAndVersionedNotes() {
        WorkingNote note = saved("原文", 0); AiSessionStore.Session source = snapshot(note);
        assertTrue(AiResultApplier.matches(resolver, note, source));
        note.setWorkingText("本地新文字"); assertFalse(AiResultApplier.matches(resolver, note, source));
        note.setWorkingText("原文");
        ContentValues values = new ContentValues(); values.put(NoteColumns.TITLE, "外部修改");
        resolver.update(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, note.getNoteId()), values, null, null);
        assertFalse(AiResultApplier.matches(resolver, note, source));
        assertTrue(RecycleBin.trash(resolver, Collections.singleton(note.getNoteId())).success);
        assertFalse(AiResultApplier.matches(resolver, note, source));
    }

    public void testApplyMergesTagsAndDiscardRestoresCheckpointAfterAutosave() {
        WorkingNote note = saved("原文", 0); note.setTitle("原标题"); note.setTags(NoteTags.STUDY); assertTrue(note.saveNote());
        NoteEditSession checkpoint = note.beginEditSession();
        AiResultApplier.apply(note, new AiSessionStore.Selection("建议标题", "新正文", true, true, false, NoteTags.WORK), false);
        assertEquals("建议标题", note.getTitle()); assertEquals(NoteTags.STUDY | NoteTags.WORK, note.getTags());
        assertTrue(note.saveNote()); assertTrue(note.discardChanges(checkpoint));
        WorkingNote restored = WorkingNote.load(context, note.getNoteId());
        assertEquals("原文", restored.getContent()); assertEquals("原标题", restored.getTitle()); assertEquals(NoteTags.STUDY, restored.getTags());
    }

    public void testAppendPreservesCompletedTasksAndReplacementIsAtomic() {
        WorkingNote note = saved("√ 已完成\n□ 未完成\n", 0);
        note.setTitle("原题"); note.setCheckListMode(TextNote.MODE_CHECK_LIST); assertTrue(note.saveNote());
        AiSessionStore.Selection selected = new AiSessionStore.Selection("新题", "□ 新任务\n", true, true, true, NoteTags.TODO);
        try { AiResultApplier.apply(note, selected, false); fail(); } catch (IllegalArgumentException expected) { }
        assertEquals("原题", note.getTitle()); assertEquals("√ 已完成\n□ 未完成\n", note.getContent());
        AiResultApplier.apply(note, selected, true);
        assertTrue(note.getContent().startsWith("√ 已完成\n□ 未完成\n"));
        assertTrue(note.getContent().contains("□ 新任务"));
    }

    public void testDraftUsesOpaqueTokenAndDiscardRemovesAutosavedDraft() {
        AiSessionStore.Session source = new AiSessionStore.Session("原题", "原文", false, 0, -1, 0, NoteTags.STUDY);
        source.selection = new AiSessionStore.Selection("新题", "□ 新任务\n", true, true, true, NoteTags.TODO);
        Intent intent = AiDraft.editorIntent(context, source);
        assertFalse(intent.hasExtra(Notes.INTENT_EXTRA_OCR_TEXT));
        assertNotNull(intent.getStringExtra(AiSessionStore.EXTRA_DRAFT));
        AiSessionStore.Session draft = AiSessionStore.get(intent.getStringExtra(AiSessionStore.EXTRA_DRAFT));
        assertEquals(NoteTags.STUDY | NoteTags.TODO, draft.tags);
        WorkingNote note = WorkingNote.createEmptyNote(context, 0, AppWidgetManager.INVALID_APPWIDGET_ID, Notes.TYPE_WIDGET_INVALIDE, 0);
        NoteEditSession checkpoint = note.beginEditSession(); note.setTitle(draft.title); note.setWorkingText(draft.body);
        assertTrue(note.saveNote()); long id = note.getNoteId(); assertTrue(note.discardChanges(checkpoint));
        assertFalse(net.micode.notes.tool.DataUtils.existInNoteDatabase(resolver, id));
        AiSessionStore.remove(draft.token);
    }

    public void testEditorAppliesAndUndoesModeChangeWithoutLosingTitle() {
        WorkingNote note = saved("原文", 0); launchEditor(note.getNoteId());
        onMain(() -> {
            invoke(editor, "getWorkingText", new Class<?>[0]);
            WorkingNote working = (WorkingNote) get(editor, NoteEditActivity.class, "mWorkingNote");
            AiSessionStore.Session source = snapshot(working);
            source.selection = new AiSessionStore.Selection("新题", "□ 完成任务\n", true, true, true, NoteTags.TODO);
            AiEditState state = (AiEditState) get(editor, NoteEditActivity.class, "mAiState");
            state.pendingToken = AiSessionStore.put(source);
            invoke(editor, "receiveAiResult", new Class<?>[] {int.class, Intent.class}, Activity.RESULT_OK,
                    new Intent().putExtra(AiSessionStore.EXTRA_SESSION, source.token).putExtra(AiSessionStore.EXTRA_ACTION, "replace"));
            assertEquals("新题", working.getTitle()); assertEquals(TextNote.MODE_CHECK_LIST, working.getCheckListMode());
            invoke(editor, "undoAiChange", new Class<?>[0]);
            assertEquals("原文", working.getContent()); assertEquals("", working.getTitle()); assertEquals(0, working.getCheckListMode());
        });
    }

    public void testPreviewDiscardAndRecreationPreserveOriginalWithoutNetwork() throws Exception {
        WorkingNote note = saved("原文不变", 0); openHome();
        AiSessionStore.Session source = snapshot(note); String token = AiSessionStore.put(source);
        preview = (AiPreviewActivity) getInstrumentation().startActivitySync(new Intent(target, AiPreviewActivity.class)
                .putExtra(AiSessionStore.EXTRA_SESSION, token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        AiRequest input = request("organize"); AiResult result = AiResultValidator.parse(response(input).toString(), input);
        onMain(() -> {
            AiController controller = (AiController) preview.getFragmentManager().findFragmentByTag("ai_controller");
            controller.request = input; controller.result = result; controller.state = AiController.State.PREVIEW;
            preview.onAiChanged();
            ((EditText) preview.findViewById(R.id.ai_result_body)).setText("用户校对后的结果");
            ((CheckBox) preview.findViewById(R.id.ai_use_title)).setChecked(false);
            invoke(preview, "capture", new Class<?>[0]);
            assertEquals("用户校对后的结果", controller.draftBody); assertFalse(controller.useTitle);
        });
        android.app.Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(AiPreviewActivity.class.getName(), null, false);
        try {
            onMain(() -> preview.recreate());
            preview = (AiPreviewActivity) getInstrumentation().waitForMonitorWithTimeout(monitor, 6000);
            assertNotNull(preview);
            onMain(() -> {
                assertEquals("用户校对后的结果", ((EditText) preview.findViewById(R.id.ai_result_body)).getText().toString());
                assertFalse(((CheckBox) preview.findViewById(R.id.ai_use_title)).isChecked());
                preview.onBackPressed();
            });
        } finally { getInstrumentation().removeMonitor(monitor); }
        assertEquals("原文不变", WorkingNote.load(context, note.getNoteId()).getContent());
        assertNull(AiSessionStore.get(token));
    }

    public void testEditorAiMenuDoesNotAdvanceExplicitCheckpoint() {
        WorkingNote note = saved("原文", 0); launchEditor(note.getNoteId());
        onMain(() -> {
            ((EditText) editor.findViewById(R.id.note_edit_view)).setText("发起前的新文字");
            invoke(editor, "saveNoteOrShowError", new Class<?>[0]);
            WorkingNote working = (WorkingNote) get(editor, NoteEditActivity.class, "mWorkingNote");
            NoteEditSession checkpoint = (NoteEditSession) get(editor, NoteEditActivity.class, "mEditSession");
            assertTrue(checkpoint.hasChanges(working)); assertTrue(working.discardChanges(checkpoint));
        });
        assertEquals("原文", WorkingNote.load(context, note.getNoteId()).getContent());
    }

    public void testAiDraftEditorCapturesEmptyCheckpointBeforeImport() {
        openHome();
        AiSessionStore.Session source = new AiSessionStore.Session("原题", "原文", false, 0, -1, 0, NoteTags.STUDY);
        source.selection = new AiSessionStore.Selection("生成标题", "□ 生成任务\n", true, true, true, NoteTags.TODO);
        editor = (NoteEditActivity) getInstrumentation().startActivitySync(AiDraft.editorIntent(target, source)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        long[] id = new long[1];
        onMain(() -> {
            WorkingNote working = (WorkingNote) get(editor, NoteEditActivity.class, "mWorkingNote");
            assertEquals("生成标题", working.getTitle());
            assertEquals(NoteTags.STUDY | NoteTags.TODO, working.getTags());
            assertEquals(TextNote.MODE_CHECK_LIST, working.getCheckListMode());
            invoke(editor, "saveNote", new Class<?>[0]); id[0] = working.getNoteId(); assertTrue(id[0] > 0);
            invoke(editor, "discardAndExit", new Class<?>[0]);
        });
        assertFalse(net.micode.notes.tool.DataUtils.existInNoteDatabase(resolver, id[0]));
    }

    public void testChangedEditorRejectsStaleResult() {
        WorkingNote note = saved("原文", 0); launchEditor(note.getNoteId());
        String[] previewToken = new String[1];
        onMain(() -> {
            WorkingNote working = (WorkingNote) get(editor, NoteEditActivity.class, "mWorkingNote");
            AiSessionStore.Session source = snapshot(working);
            source.selection = new AiSessionStore.Selection("建议题", "建议正文", true, true, false, 0);
            AiEditState state = (AiEditState) get(editor, NoteEditActivity.class, "mAiState");
            state.pendingToken = AiSessionStore.put(source);
            previewToken[0] = source.token;
            ((EditText) editor.findViewById(R.id.note_edit_view)).setText("请求后新增的内容");
            invoke(editor, "receiveAiResult", new Class<?>[] {int.class, Intent.class}, Activity.RESULT_OK,
                    new Intent().putExtra(AiSessionStore.EXTRA_SESSION, source.token).putExtra(AiSessionStore.EXTRA_ACTION, "replace"));
            assertEquals("请求后新增的内容", working.getContent());
            AlertDialog conflict = (AlertDialog) get(editor, NoteEditActivity.class, "mFeatureDialog");
            assertTrue(conflict.isShowing()); conflict.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        });
        waitFor(() -> AiSessionStore.get(previewToken[0]) == null);
    }

    public void testPreviewAppliesOnlySelectedEditedTasks() throws Exception {
        WorkingNote note = saved("小王周五完成登录页；确认接口", 0); openHome();
        AiSessionStore.Session source = snapshot(note); AiSessionStore.put(source);
        preview = (AiPreviewActivity) getInstrumentation().startActivitySync(new Intent(target, AiPreviewActivity.class)
                .putExtra(AiSessionStore.EXTRA_SESSION, source.token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        AiRequest input = new AiRequest("", source.body, false, "extract_tasks", "meeting", "zh-CN");
        JSONObject first = new JSONObject().put("text", "完成登录页").put("owner", "小王").put("due_text", "周五")
                .put("source_quote", "小王周五完成登录页");
        JSONObject second = new JSONObject().put("text", "确认接口").put("owner", JSONObject.NULL)
                .put("due_text", JSONObject.NULL).put("source_quote", "确认接口");
        AiResult output = AiResultValidator.parse(response(input).put("body", "")
                .put("tasks", new JSONArray().put(first).put(second)).toString(), input);
        android.content.SharedPreferences preferences = target.getSharedPreferences("notes_ai", 0);
        boolean hadEnabled = preferences.contains("enabled"), enabled = preferences.getBoolean("enabled", false);
        try {
            preferences.edit().putBoolean("enabled", true).commit();
            onMain(() -> {
                AiController controller = (AiController) preview.getFragmentManager().findFragmentByTag("ai_controller");
                controller.request = input; controller.result = output; controller.state = AiController.State.PREVIEW; preview.onAiChanged();
                android.widget.LinearLayout rows = (android.widget.LinearLayout) preview.findViewById(R.id.ai_tasks);
                ((EditText) rows.getChildAt(1)).setText("完成登录页并检查布局");
                ((CheckBox) rows.getChildAt(3)).setChecked(false);
                ((CheckBox) preview.findViewById(R.id.ai_use_title)).setChecked(false);
                invoke(preview, "accept", new Class<?>[] {String.class}, "append");
                assertEquals("□ 完成登录页并检查布局\n", source.selection.body);
                assertTrue(source.selection.checklist); assertFalse(source.selection.useTitle);
            });
            assertEquals("小王周五完成登录页；确认接口", WorkingNote.load(context, note.getNoteId()).getContent());
        } finally {
            AiSessionStore.remove(source.token);
            android.content.SharedPreferences.Editor edit = preferences.edit();
            if (hadEnabled) { edit.putBoolean("enabled", enabled); } else { edit.remove("enabled"); }
            edit.commit();
        }
    }

    public static class DelayedController extends AiController {
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        @Override protected AiClient createClient() {
            return new AiClient() {
                @Override public AiResult transform(String endpoint, String token, AiRequest request) throws Exception {
                    entered.countDown();
                    while (true) { try { release.await(); break; } catch (InterruptedException ignored) { } }
                    return AiResultValidator.parse(new JSONObject().put("request_id", request.id).put("schema_version", 1)
                            .put("title", "晚到标题").put("body", "晚到正文").put("summary", "摘要")
                            .put("tasks", new JSONArray()).put("warnings", new JSONArray()).put("suggested_tags", new JSONArray()).toString(), request);
                }
            };
        }
    }

    public void testCancelledControllerIgnoresLateTransportCompletion() throws Exception {
        openHome(); DelayedController controller = new DelayedController();
        android.content.SharedPreferences preferences = target.getSharedPreferences("notes_ai", 0);
        // Keep the real encrypted configuration intact; restore the complete map in finally.
        java.util.Map<String, ?> original = preferences.getAll();
        try {
            AiSettings.save(target, "https://example.test", "synthetic-test-credential-only", true);
            onMain(() -> {
                home.getFragmentManager().beginTransaction().add(controller, "delayed_ai_test").commit();
                home.getFragmentManager().executePendingTransactions(); controller.generate(request("organize"));
            });
            assertTrue(controller.entered.await(3, TimeUnit.SECONDS));
            onMain(controller::cancel); controller.release.countDown(); SystemClock.sleep(150);
            onMain(() -> { assertEquals(AiController.State.CANCELLED, controller.state); assertNull(controller.result); });
        } finally {
            controller.release.countDown();
            onMain(() -> { home.getFragmentManager().beginTransaction().remove(controller).commit(); home.getFragmentManager().executePendingTransactions(); });
            android.content.SharedPreferences.Editor edit = preferences.edit().clear();
            for (java.util.Map.Entry<String, ?> entry : original.entrySet()) {
                if (entry.getValue() instanceof String) { edit.putString(entry.getKey(), (String) entry.getValue()); }
                if (entry.getValue() instanceof Boolean) { edit.putBoolean(entry.getKey(), (Boolean) entry.getValue()); }
            }
            edit.commit();
        }
    }
}
