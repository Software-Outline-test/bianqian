package net.micode.notes;

import android.app.AlertDialog;
import android.app.Instrumentation;
import android.app.LocaleManager;
import android.appwidget.AppWidgetManager;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.LocaleList;
import android.os.SystemClock;
import android.preference.PreferenceManager;
import android.provider.MediaStore;
import android.test.InstrumentationTestCase;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;

import net.micode.notes.ai.AiRequest;
import net.micode.notes.ai.AiSettings;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.Notes.TextNote;
import net.micode.notes.model.NoteTags;
import net.micode.notes.model.RecycleBin;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.ocr.OcrController;
import net.micode.notes.ui.AiPreviewActivity;
import net.micode.notes.ui.NoteEditActivity;
import net.micode.notes.ui.OcrImportActivity;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** EXPLICIT local setup/live smoke only. Not part of ordinary isolated regression suites. */
public class LocalAiSetupTest extends InstrumentationTestCase {
    private static final String TITLE = "测试1｜项目会议记录";
    private static final String BODY = "今天讨论了登录页，小王负责周五前完成。接口方案由小李周三确认。\n下次会议要看原型，时间尚未确定。";
    private Context context;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        context = getInstrumentation().getTargetContext();
    }

    public void testConfigureLocalAiAndSeedExamples() throws Exception {
        if (!explicitMode("notes_local_setup")) {
            return;
        }
        File incoming = new File(context.getFilesDir(), "ai-local-setup.json");
        assertTrue("Run scripts/local_ai_device.py first", incoming.isFile());
        JSONObject config;
        try (FileInputStream input = new FileInputStream(incoming);
                ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                assertTrue(bytes.size() + count <= 8192);
                bytes.write(buffer, 0, count);
            }
            config = new JSONObject(bytes.toString("UTF-8"));
        }
        assertEquals("https://127.0.0.1:8765", config.getString("endpoint"));
        String previousModel = AiSettings.model(context);
        try {
            AiSettings.save(context, config.getString("endpoint"), config.getString("token"), true);
            if (!previousModel.isEmpty()) {
                AiSettings.selectModel(context, previousModel);
            }
        } finally {
            assertTrue(incoming.delete());
        }
        PreferenceManager.getDefaultSharedPreferences(context)
                .edit()
                .putBoolean("net.micode.notes.introduction", true)
                .commit();
        if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(LocaleManager.class)
                    .setApplicationLocales(LocaleList.forLanguageTags("zh-CN"));
        }
        seed(TITLE, BODY, NoteTags.WORK | NoteTags.MEETING, false);
        seed(
                "测试2｜课程知识摘录",
                "栈是后进先出，队列是先进先出。\n二叉树每个节点最多有两个子节点。\n今天还没有复习隔离级别，需要下次继续学习。",
                NoteTags.STUDY,
                false);
        seed("测试3｜已有勾选清单", "√ 已完成环境准备\n□ 核对演示文稿\n□ 检查接口\n", NoteTags.TODO, true);
        StringBuilder longInput = new StringBuilder();
        for (int i = 0; i < AiRequest.MAX_INPUT + 1; i++) {
            longInput.append('测');
        }
        seed("测试4｜超长输入保护", longInput.toString(), NoteTags.REFERENCE, false);
        seedOcrImage();
    }

    private long find(String title) {
        try (Cursor cursor =
                context.getContentResolver()
                        .query(
                                Notes.CONTENT_NOTE_URI,
                                new String[] {NoteColumns.ID},
                                RecycleBin.ACTIVE
                                        + " AND "
                                        + NoteColumns.TYPE
                                        + "=? AND "
                                        + NoteColumns.TITLE
                                        + "=?",
                                new String[] {String.valueOf(Notes.TYPE_NOTE), title},
                                null)) {
            return cursor != null && cursor.moveToFirst() ? cursor.getLong(0) : 0;
        }
    }

    private void seed(String title, String body, int tags, boolean checklist) {
        if (find(title) > 0) {
            return;
        } // Rerunning setup never overwrites a user's edits.
        WorkingNote note =
                WorkingNote.createEmptyNote(
                        context,
                        0,
                        AppWidgetManager.INVALID_APPWIDGET_ID,
                        Notes.TYPE_WIDGET_INVALIDE,
                        0);
        note.setTitle(title);
        note.setWorkingText(body);
        note.setTags(tags);
        note.setCheckListMode(checklist ? TextNote.MODE_CHECK_LIST : 0);
        assertTrue(note.saveNote());
    }

    private void seedOcrImage() throws Exception {
        if (Build.VERSION.SDK_INT < 29) {
            return;
        }
        String name = "AI便签课堂测试.png";
        try (Cursor cursor =
                context.getContentResolver()
                        .query(
                                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                                new String[] {MediaStore.Images.Media._ID},
                                MediaStore.Images.Media.DISPLAY_NAME + "=?",
                                new String[] {name},
                                null)) {
            if (cursor != null && cursor.moveToFirst()) {
                return;
            }
        }
        Bitmap bitmap = Bitmap.createBitmap(1400, 1000, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(Color.WHITE);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.BLACK);
        paint.setTextSize(48);
        String[] lines = {"课程笔记：数据结构", "栈：后进先出", "队列：先进先出", "二叉树：每个节点最多两个子节点", "复习任务：周五前整理课程要点"};
        for (int i = 0; i < lines.length; i++) {
            canvas.drawText(lines[i], 70, 120 + i * 150, paint);
        }
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/NotesAiTest");
        Uri uri =
                context.getContentResolver()
                        .insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        assertNotNull(uri);
        try (OutputStream output = context.getContentResolver().openOutputStream(uri)) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output));
        } finally {
            bitmap.recycle();
        }
    }

    /** Explicit real tool loop: floating chat -> search/read -> saved checklist -> undo. */
    public void testLiveFloatingAgentCreatesAndUndoesChecklist() throws Exception {
        if (!explicitMode("notes_live_ai")) {
            return;
        }
        assertTrue("Configure the local HTTPS gateway first", AiSettings.enabled(context));
        net.micode.notes.ai.AgentSession session = net.micode.notes.ai.AgentSession.get(context);
        long source = find(TITLE);
        assertTrue(source > 0);
        String before = WorkingNote.load(context, source).getContent();
        net.micode.notes.ui.NotesListActivity home =
                (net.micode.notes.ui.NotesListActivity)
                        getInstrumentation()
                                .startActivitySync(
                                        new Intent(
                                                        context,
                                                        net.micode.notes.ui.NotesListActivity.class)
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            onMain(
                    () ->
                            home.getWindow()
                                    .getDecorView()
                                    .findViewById(R.id.agent_avatar)
                                    .performClick());
            waitFor(() -> !session.modelsLoading && session.models != null, 15000);
            onMain(
                    () -> {
                        net.micode.notes.ui.AgentUi.Host host =
                                (net.micode.notes.ui.AgentUi.Host)
                                        home.getFragmentManager()
                                                .findFragmentByTag("notes_agent_host");
                        android.app.Dialog panel = (android.app.Dialog) get(host, "dialog");
                        ((EditText) panel.findViewById(R.id.agent_input))
                                .setText("把《" + TITLE + "》提取成待办清单，保存为一张新便签，保留原文。不要只回复建议，请执行保存。");
                        panel.findViewById(R.id.agent_send).performClick();
                        assertTrue(session.running);
                    });
            waitFor(() -> !session.running, 120000);
            long created = session.lastResultId;
            StringBuilder conversation = new StringBuilder();
            for (net.micode.notes.ai.AgentSession.Line line : session.lines()) {
                conversation.append(line.text).append('\n');
            }
            assertTrue(conversation.toString(), created > 0 && created != source);
            WorkingNote result = WorkingNote.load(context, created);
            assertNotNull(result);
            assertEquals(TextNote.MODE_CHECK_LIST, result.getCheckListMode());
            assertTrue(
                    result.getContent(),
                    result.getContent().contains("小王") && result.getContent().contains("小李"));
            assertEquals(before, WorkingNote.load(context, source).getContent());
            capture("agent-live-checklist.png");
            onMain(session::undo);
            waitFor(() -> !session.running, 5000);
            assertEquals(0, session.lastResultId);
            assertFalse(
                    net.micode.notes.tool.DataUtils.visibleInNoteDatabase(
                            context.getContentResolver(), created, Notes.TYPE_NOTE));
            assertEquals(before, WorkingNote.load(context, source).getContent());
        } finally {
            onMain(home::finish);
        }
    }

    /** Explicitly invokes a real model once, then restores the seeded note via editor undo. */
    public void testLiveAiPreviewAppendAndUndo() throws Exception {
        if (!explicitMode("notes_live_ai")) {
            return;
        }
        assertTrue("Configure the local HTTPS gateway first", AiSettings.enabled(context));
        long id = find(TITLE);
        assertTrue(id > 0);
        WorkingNote original = WorkingNote.load(context, id);
        String originalTitle = original.getTitle(), originalBody = original.getContent();
        NoteEditActivity editor =
                (NoteEditActivity)
                        getInstrumentation()
                                .startActivitySync(
                                        new Intent(context, NoteEditActivity.class)
                                                .setAction(Intent.ACTION_VIEW)
                                                .putExtra(Intent.EXTRA_UID, id)
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        AiPreviewActivity[] preview = new AiPreviewActivity[1];
        Instrumentation.ActivityMonitor monitor =
                getInstrumentation().addMonitor(AiPreviewActivity.class.getName(), null, false);
        try {
            onMain(() -> invoke(editor, "openAiAssistant"));
            preview[0] =
                    (AiPreviewActivity)
                            getInstrumentation().waitForMonitorWithTimeout(monitor, 10000);
            assertNotNull(preview[0]);
            waitFor(() -> ((Spinner) preview[0].findViewById(R.id.ai_model)).getCount() > 0, 15000);
            onMain(
                    () -> {
                        ((Spinner) preview[0].findViewById(R.id.ai_operation)).setSelection(3);
                        preview[0].findViewById(R.id.ai_generate).performClick();
                    });
            onMain(
                    () -> {
                        AlertDialog dialog = (AlertDialog) get(preview[0], "dialog");
                        assertNotNull(dialog);
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                    });
            waitFor(
                    () ->
                            ((LinearLayout) preview[0].findViewById(R.id.ai_tasks)).getChildCount()
                                    >= 6,
                    35000);
            assertEquals(originalBody, WorkingNote.load(context, id).getContent());
            capture("ai-live-preview.png");
            onMain(() -> preview[0].findViewById(R.id.ai_append).performClick());
            waitFor(
                    () ->
                            !((EditText) editor.findViewById(R.id.note_edit_view))
                                            .getText()
                                            .toString()
                                            .equals(originalBody)
                                    || ((WorkingNote) get(editor, "mWorkingNote"))
                                                    .getCheckListMode()
                                            == TextNote.MODE_CHECK_LIST,
                    5000);
            onMain(
                    () -> {
                        WorkingNote working = (WorkingNote) get(editor, "mWorkingNote");
                        assertTrue(working.getContent().startsWith(originalBody));
                        assertTrue(working.getContent().contains("□"));
                    });
            onMain(() -> invoke(editor, "undoAiChange"));
            onMain(
                    () -> {
                        WorkingNote working = (WorkingNote) get(editor, "mWorkingNote");
                        assertEquals(originalBody, working.getContent());
                        assertEquals(originalTitle, working.getTitle());
                        invoke(editor, "saveCheckpointOrShowError");
                    });
        } finally {
            getInstrumentation().removeMonitor(monitor);
            onMain(
                    () -> {
                        if (preview[0] != null && !preview[0].isFinishing()) {
                            preview[0].onBackPressed();
                        }
                        editor.finish();
                    });
        }
    }

    /** Explicit second live call: local Chinese OCR -> AI course notes -> disposable new draft. */
    public void testLiveOcrToAiDraft() throws Exception {
        if (!explicitMode("notes_live_ai")) {
            return;
        }
        assertTrue(AiSettings.enabled(context));
        Uri image;
        try (Cursor cursor =
                context.getContentResolver()
                        .query(
                                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                                new String[] {MediaStore.Images.Media._ID},
                                MediaStore.Images.Media.DISPLAY_NAME + "=?",
                                new String[] {"AI便签课堂测试.png"},
                                null)) {
            assertNotNull(cursor);
            assertTrue(cursor.moveToFirst());
            image =
                    ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0));
        }
        OcrImportActivity ocr =
                (OcrImportActivity)
                        getInstrumentation()
                                .startActivitySync(
                                        new Intent(context, OcrImportActivity.class)
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        OcrController recognizer = (OcrController) get(ocr, "mController");
        AiPreviewActivity[] preview = new AiPreviewActivity[1];
        NoteEditActivity[] draft = new NoteEditActivity[1];
        Instrumentation.ActivityMonitor previewMonitor =
                getInstrumentation().addMonitor(AiPreviewActivity.class.getName(), null, false);
        Instrumentation.ActivityMonitor editorMonitor =
                getInstrumentation().addMonitor(NoteEditActivity.class.getName(), null, false);
        try {
            onMain(() -> recognizer.load(image));
            waitFor(() -> !recognizer.isBusy() && recognizer.getImage() != null, 15000);
            onMain(recognizer::recognize);
            waitFor(() -> !recognizer.isBusy() && recognizer.getResult() != null, 20000);
            onMain(
                    () -> {
                        String text =
                                ((EditText) ocr.findViewById(R.id.ocr_text)).getText().toString();
                        assertTrue(text.contains("栈"));
                        assertTrue(text.contains("队列"));
                        invoke(ocr, "openAiPreviewLegacy");
                    });
            preview[0] =
                    (AiPreviewActivity)
                            getInstrumentation().waitForMonitorWithTimeout(previewMonitor, 10000);
            assertNotNull(preview[0]);
            waitFor(() -> ((Spinner) preview[0].findViewById(R.id.ai_model)).getCount() > 0, 15000);
            onMain(
                    () -> {
                        ((Spinner) preview[0].findViewById(R.id.ai_operation)).setSelection(2);
                        ((Spinner) preview[0].findViewById(R.id.ai_format)).setSelection(1);
                        preview[0].findViewById(R.id.ai_generate).performClick();
                    });
            onMain(
                    () ->
                            ((AlertDialog) get(preview[0], "dialog"))
                                    .getButton(AlertDialog.BUTTON_POSITIVE)
                                    .performClick());
            waitFor(
                    () ->
                            !((EditText) preview[0].findViewById(R.id.ai_result_body))
                                    .getText()
                                    .toString()
                                    .trim()
                                    .isEmpty(),
                    35000);
            onMain(
                    () -> {
                        String body =
                                ((EditText) preview[0].findViewById(R.id.ai_result_body))
                                        .getText()
                                        .toString();
                        assertTrue(body.contains("栈"));
                        assertTrue(body.contains("队列"));
                        android.widget.ScrollView scroll =
                                (android.widget.ScrollView)
                                        ((android.view.ViewGroup)
                                                        preview[0].findViewById(
                                                                android.R.id.content))
                                                .getChildAt(0);
                        scroll.fullScroll(android.view.View.FOCUS_DOWN);
                    });
            capture("ai-live-ocr-preview.png");
            onMain(() -> preview[0].findViewById(R.id.ai_new_note).performClick());
            draft[0] =
                    (NoteEditActivity)
                            getInstrumentation().waitForMonitorWithTimeout(editorMonitor, 10000);
            assertNotNull(draft[0]);
            onMain(
                    () -> {
                        WorkingNote working = (WorkingNote) get(draft[0], "mWorkingNote");
                        assertTrue(working.getContent().contains("栈"));
                        assertTrue(working.getContent().contains("队列"));
                        invoke(draft[0], "discardAndExit");
                    });
        } finally {
            getInstrumentation().removeMonitor(previewMonitor);
            getInstrumentation().removeMonitor(editorMonitor);
            onMain(
                    () -> {
                        if (draft[0] != null && !draft[0].isFinishing()) {
                            invoke(draft[0], "discardAndExit");
                        }
                        if (preview[0] != null && !preview[0].isFinishing()) {
                            preview[0].onBackPressed();
                        }
                        ocr.finish();
                    });
        }
    }

    private boolean explicitMode(String flag) {
        Bundle arguments =
                ((android.test.InstrumentationTestRunner) getInstrumentation()).getArguments();
        if (arguments != null && "true".equals(arguments.getString(flag))) {
            return true;
        }
        Bundle notice = new Bundle();
        notice.putString("stream", "SKIPPED: explicit -e " + flag + " true required.\n");
        getInstrumentation().sendStatus(2, notice);
        return false;
    }

    private interface Ready {
        boolean ready();
    }

    /** Explicit paid workflow: two real choice steps -> editable map -> source-safe backtrack. */
    public void testLiveGuidedMindMapAndBacktrack() throws Exception {
        if (!explicitMode("notes_live_ai")) {
            return;
        }
        assertTrue(AiSettings.enabled(context));
        net.micode.notes.ai.AgentSession session = net.micode.notes.ai.AgentSession.get(context);
        long source = find("测试2｜课程知识摘录");
        assertTrue(source > 0);
        String original = WorkingNote.load(context, source).getContent();
        net.micode.notes.ui.NotesListActivity home =
                (net.micode.notes.ui.NotesListActivity)
                        getInstrumentation()
                                .startActivitySync(
                                        new Intent(
                                                        context,
                                                        net.micode.notes.ui.NotesListActivity.class)
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        NoteEditActivity[] resultEditor = new NoteEditActivity[1];
        Instrumentation.ActivityMonitor monitor =
                getInstrumentation().addMonitor(NoteEditActivity.class.getName(), null, false);
        try {
            onMain(
                    () ->
                            home.getWindow()
                                    .getDecorView()
                                    .findViewById(R.id.agent_avatar)
                                    .performClick());
            waitFor(() -> !session.modelsLoading && session.models != null, 15000);
            onMain(
                    () ->
                            assertTrue(
                                    session.send(
                                            "请先用ask_user让我一步一步选择：第一步单选输出格式（思维导图或文字提纲）；第二步多选保留哪些知识点（栈、队列、二叉树）。等我完成这两步，再读取《测试2｜课程知识摘录》，按照选择的内容生成结果，保存成一张新便签，保留原文。现在只问第一步。")));
            waitFor(() -> !session.running, 60000);
            assertNotNull(session.question());
            assertFalse(session.question().multiple);
            chooseLive(session, "思维");
            waitFor(() -> !session.running, 60000);
            assertNotNull(session.question());
            assertTrue(session.question().multiple);
            capture("agent-v2-choices.png");
            onMain(session::back);
            waitFor(() -> !session.running, 5000);
            assertFalse(session.question().multiple);
            chooseLive(session, "思维");
            waitFor(() -> !session.running, 60000);
            assertTrue(session.question().multiple);
            chooseLive(session, "栈", "队列");
            waitFor(() -> !session.running, 120000);
            long created = session.lastResultId;
            assertTrue(liveTranscript(session), created > 0 && created != source);
            WorkingNote output = WorkingNote.load(context, created);
            assertFalse(output.getMindMap().isEmpty());
            net.micode.notes.model.MindMap.parse(output.getMindMap());
            assertTrue(
                    output.getContent(),
                    output.getContent().contains("栈") && output.getContent().contains("队列"));
            assertFalse(output.getContent(), output.getContent().contains("二叉"));
            assertEquals(original, WorkingNote.load(context, source).getContent());
            onMain(
                    () -> {
                        net.micode.notes.ui.AgentUi.Host host =
                                (net.micode.notes.ui.AgentUi.Host)
                                        home.getFragmentManager()
                                                .findFragmentByTag("notes_agent_host");
                        android.app.Dialog panel = (android.app.Dialog) get(host, "dialog");
                        android.view.View root = panel.getWindow().getDecorView();
                        findButton(root, "结果").performClick();
                    });
            resultEditor[0] =
                    (NoteEditActivity)
                            getInstrumentation().waitForMonitorWithTimeout(monitor, 10000);
            assertNotNull(resultEditor[0]);
            onMain(
                    () ->
                            assertEquals(
                                    android.view.View.VISIBLE,
                                    resultEditor[0]
                                            .findViewById(R.id.mind_map_section)
                                            .getVisibility()));
            capture("agent-v2-note-map.png");
            onMain(() -> resultEditor[0].finish());
            waitFor(() -> resultEditor[0].isDestroyed(), 5000);
            onMain(
                    () -> {
                        net.micode.notes.ui.AgentUi.toggle(home);
                        session.back();
                    });
            waitFor(() -> !session.running, 5000);
            assertNotNull(liveTranscript(session), session.question());
            assertTrue(session.question().multiple);
            assertFalse(
                    net.micode.notes.tool.DataUtils.visibleInNoteDatabase(
                            context.getContentResolver(), created, Notes.TYPE_NOTE));
            assertEquals(original, WorkingNote.load(context, source).getContent());
        } finally {
            getInstrumentation().removeMonitor(monitor);
            onMain(
                    () -> {
                        if (resultEditor[0] != null) {
                            resultEditor[0].finish();
                        }
                        home.finish();
                    });
        }
    }

    /** Explicit paid smoke: real native composer -> existing note map -> same-page undo. */
    public void testLiveInPlaceMindMapAndUndo() throws Exception {
        if (!explicitMode("notes_live_ai")) return;
        assertTrue(AiSettings.enabled(context));
        WorkingNote source = WorkingNote.createEmptyNote(context,0,AppWidgetManager.INVALID_APPWIDGET_ID,Notes.TYPE_WIDGET_INVALIDE,0);
        source.setTitle("交互验证｜原便签内导图");
        String original="栈是后进先出，队列是先进先出。\n二叉树每个节点最多有两个子节点。";
        source.setWorkingText(original); assertTrue(source.saveNote());
        long id=source.getNoteId();
        NoteEditActivity page=(NoteEditActivity)getInstrumentation().startActivitySync(
                new Intent(context,NoteEditActivity.class).setAction(Intent.ACTION_VIEW)
                        .putExtra(Intent.EXTRA_UID,id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        net.micode.notes.ai.AgentSession session=net.micode.notes.ai.AgentSession.get(context);
        try {
            onMain(() -> { session.clear(); net.micode.notes.ui.AgentUi.toggle(page); });
            waitFor(() -> !session.modelsLoading && session.models!=null,15000);
            onMain(() -> {
                Object host=page.getFragmentManager().findFragmentByTag("notes_agent_host");
                android.app.Dialog panel=(android.app.Dialog)get(host,"dialog");
                ((EditText)panel.findViewById(R.id.agent_input)).setText("请直接为当前便签生成可编辑的思维导图，保留原文，不要另存，不用再询问。最多6个节点。");
                panel.findViewById(R.id.agent_send).performClick();
            });
            waitFor(() -> !session.running,60000);
            assertEquals(liveTranscript(session),id,session.lastResultId);
            WorkingNote result=WorkingNote.load(context,id);
            assertEquals(original,result.getContent()); assertFalse(result.getMindMap().isEmpty());
            assertEquals("交互验证｜原便签内导图",result.getTitle());
            onMain(() -> {
                assertEquals(android.view.View.VISIBLE,page.findViewById(R.id.mind_map_section).getVisibility());
                Object host=page.getFragmentManager().findFragmentByTag("notes_agent_host");
                ((android.app.Dialog)get(host,"dialog")).dismiss();
            });
            capture("agent-inline-note-map.png");
            onMain(session::undo); waitFor(() -> !session.running,5000);
            assertEquals("",WorkingNote.load(context,id).getMindMap());
            assertEquals(original,WorkingNote.load(context,id).getContent());
            onMain(() -> assertEquals(android.view.View.GONE,page.findViewById(R.id.mind_map_section).getVisibility()));
        } finally {
            onMain(page::finish);
            context.getContentResolver().delete(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI,id),null,null);
        }
    }


    /** Explicit paid regression for the home-screen single-source path. */
    public void testLiveHomeInPlaceMindMapAndUndo() throws Exception {
        if(!explicitMode("notes_live_ai"))return;
        WorkingNote source=WorkingNote.createEmptyNote(context,0,AppWidgetManager.INVALID_APPWIDGET_ID,Notes.TYPE_WIDGET_INVALIDE,0);
        source.setTitle("交互验证｜首页原地导图");String original="栈是后进先出，队列是先进先出。二叉树每个节点最多有两个子节点。";
        source.setWorkingText(original);assertTrue(source.saveNote());long id=source.getNoteId();
        net.micode.notes.ui.NotesListActivity home=(net.micode.notes.ui.NotesListActivity)getInstrumentation().startActivitySync(new Intent(context,net.micode.notes.ui.NotesListActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        net.micode.notes.ai.AgentSession session=net.micode.notes.ai.AgentSession.get(context);
        try{
            onMain(()->{session.clear();net.micode.notes.ui.AgentUi.toggle(home);});
            waitFor(()->!session.modelsLoading&&session.models!=null,15000);
            onMain(()->{
                Object host=home.getFragmentManager().findFragmentByTag("notes_agent_host");android.app.Dialog panel=(android.app.Dialog)get(host,"dialog");
                ((EditText)panel.findViewById(R.id.agent_input)).setText("把《交互验证｜首页原地导图》生成思维导图，最多6个节点，直接执行。");
                panel.findViewById(R.id.agent_send).performClick();
            });
            waitFor(()->!session.running,60000);
            assertEquals(liveTranscript(session),id,session.lastResultId);
            assertEquals(original,WorkingNote.load(context,id).getContent());
            assertFalse(WorkingNote.load(context,id).getMindMap().isEmpty());
            capture("agent-direct-home-receipt.png");
            onMain(session::undo);waitFor(()->!session.running,5000);
            assertEquals("",WorkingNote.load(context,id).getMindMap());assertEquals(original,WorkingNote.load(context,id).getContent());
        }finally{
            onMain(home::finish);
            context.getContentResolver().delete(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI,id),null,null);
        }
    }


    public void testLiveManagerReferenceDeleteAndUndo() throws Exception {
        if(!explicitMode("notes_live_ai"))return;
        WorkingNote source=WorkingNote.createEmptyNote(context,0,AppWidgetManager.INVALID_APPWIDGET_ID,Notes.TYPE_WIDGET_INVALIDE,0);
        source.setTitle("临时验证｜便签管家基本操作");source.setWorkingText("周五提交报告。其他资料保持不变。");assertTrue(source.saveNote());long id=source.getNoteId();
        net.micode.notes.ui.NotesListActivity home=(net.micode.notes.ui.NotesListActivity)getInstrumentation().startActivitySync(new Intent(context,net.micode.notes.ui.NotesListActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        net.micode.notes.ai.AgentSession session=net.micode.notes.ai.AgentSession.get(context);
        try{
            onMain(()->{session.clear();net.micode.notes.ui.AgentUi.toggle(home);});waitFor(()->!session.modelsLoading&&session.models!=null,15000);
            onMain(()->assertTrue(session.send("把《临时验证｜便签管家基本操作》中的周五改成周六，其他内容保持，先给我参考版。")));
            waitFor(()->!session.running,60000);assertNotNull(liveTranscript(session),session.proposal());
            assertTrue(session.proposal().afterText.contains("周六"));assertTrue(WorkingNote.load(context,id).getContent().contains("周五"));
            capture("agent-manager-reference.png");
            onMain(()->{Object host=home.getFragmentManager().findFragmentByTag("notes_agent_host");android.app.Dialog panel=(android.app.Dialog)get(host,"dialog");findButton(panel.getWindow().getDecorView(),"采用到原便签").performClick();});
            waitFor(()->!session.running,60000);assertTrue(liveTranscript(session),WorkingNote.load(context,id).getContent().contains("周六"));
            onMain(()->assertTrue(session.send("删除《临时验证｜便签管家基本操作》这张便签。")));
            waitFor(()->!session.running,60000);assertNotNull(liveTranscript(session),session.proposal());
            assertEquals("delete",session.proposal().kind);
            onMain(()->{Object host=home.getFragmentManager().findFragmentByTag("notes_agent_host");android.app.Dialog panel=(android.app.Dialog)get(host,"dialog");findButton(panel.getWindow().getDecorView(),"移入回收站").performClick();});
            waitFor(()->!session.running,60000);assertTrue(RecycleBin.list(context.getContentResolver()).stream().anyMatch(item->item.id==id));
            onMain(session::undo);waitFor(()->!session.running,5000);assertTrue(WorkingNote.load(context,id).getContent().contains("周六"));
            onMain(session::undo);waitFor(()->!session.running,5000);assertTrue(WorkingNote.load(context,id).getContent().contains("周五"));
        }finally{onMain(home::finish);context.getContentResolver().delete(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI,id),null,null);}
    }

    private String liveTranscript(net.micode.notes.ai.AgentSession session) {
        StringBuilder out = new StringBuilder();
        for (net.micode.notes.ai.AgentSession.Line line : session.lines()) {
            out.append(line.text).append('\n');
        }
        return out.toString();
    }

    private void chooseLive(net.micode.notes.ai.AgentSession session, String... labels) {
        net.micode.notes.ai.AgentSession.Question question = session.question();
        java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
        for (String label : labels) {
            for (net.micode.notes.ai.AgentSession.Option option : question.options) {
                if (option.label.contains(label)) {
                    ids.add(option.id);
                    break;
                }
            }
        }
        assertEquals(liveTranscript(session), labels.length, ids.size());
        onMain(() -> assertTrue(session.answer(question.callId, ids, "")));
    }

    private android.widget.Button findButton(android.view.View view, String text) {
        if (view instanceof android.widget.Button
                && text.equals(((android.widget.Button) view).getText().toString())) {
            return (android.widget.Button) view;
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                android.widget.Button found = findButton(group.getChildAt(i), text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** Explicit paid image path: local OCR, user review, agent map creation, and undo. */
    public void testLiveUnifiedOcrToMindMapAndUndo() throws Exception {
        if (!explicitMode("notes_live_ai")) {
            return;
        }
        assertTrue(AiSettings.enabled(context));
        net.micode.notes.ai.AgentSession session = net.micode.notes.ai.AgentSession.get(context);
        android.net.Uri image;
        try (Cursor cursor =
                context.getContentResolver()
                        .query(
                                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                                new String[] {MediaStore.Images.Media._ID},
                                MediaStore.Images.Media.DISPLAY_NAME + "=?",
                                new String[] {"AI便签课堂测试.png"},
                                null)) {
            assertNotNull(cursor);
            assertTrue(cursor.moveToFirst());
            image =
                    ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0));
        }
        net.micode.notes.ui.NotesListActivity home =
                (net.micode.notes.ui.NotesListActivity)
                        getInstrumentation()
                                .startActivitySync(
                                        new Intent(
                                                        context,
                                                        net.micode.notes.ui.NotesListActivity.class)
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            onMain(
                    () ->
                            home.getWindow()
                                    .getDecorView()
                                    .findViewById(R.id.agent_avatar)
                                    .performClick());
            waitFor(() -> !session.modelsLoading && session.models != null, 15000);
            net.micode.notes.ui.AgentUi.Host host =
                    (net.micode.notes.ui.AgentUi.Host)
                            home.getFragmentManager().findFragmentByTag("notes_agent_host");
            net.micode.notes.ocr.OcrController ocr =
                    (net.micode.notes.ocr.OcrController) get(host, "ocr");
            onMain(() -> ocr.load(image));
            waitFor(
                    () -> !ocr.isBusy() && ocr.getResult() != null && !ocr.getResult().isEmpty(),
                    25000);
            assertTrue(ocr.getResult().contains("栈"));
            android.app.Dialog panel = (android.app.Dialog) get(host, "dialog");
            onMain(() -> panel.findViewById(R.id.agent_ocr_use).performClick());
            assertTrue(session.attachedText().contains("队列"));
            onMain(
                    () ->
                            assertTrue(
                                    session.send(
                                            "把附加的识别文字整理成可编辑的思维导图，标题为“图片课程导图”，直接保存一张新便签，无需提问。")));
            waitFor(() -> !session.running, 120000);
            long created = session.lastResultId;
            assertTrue(liveTranscript(session), created > 0);
            WorkingNote output = WorkingNote.load(context, created);
            assertFalse(output.getMindMap().isEmpty());
            assertTrue(
                    output.getContent(),
                    output.getContent().contains("栈") && output.getContent().contains("队列"));
            capture("agent-v2-ocr-map.png");
            onMain(session::undo);
            waitFor(() -> !session.running, 5000);
            assertFalse(
                    net.micode.notes.tool.DataUtils.visibleInNoteDatabase(
                            context.getContentResolver(), created, Notes.TYPE_NOTE));
        } finally {
            onMain(home::finish);
        }
    }

    private void waitFor(Ready ready, int timeout) {
        long until = SystemClock.uptimeMillis() + timeout;
        boolean[] done = new boolean[1];
        while (SystemClock.uptimeMillis() < until) {
            onMain(() -> done[0] = ready.ready());
            if (done[0]) {
                return;
            }
            SystemClock.sleep(100);
        }
        fail("Live AI screen did not reach the expected state; inspect gateway/device logs");
    }

    private void onMain(Runnable action) {
        Throwable[] failure = new Throwable[1];
        getInstrumentation()
                .runOnMainSync(
                        () -> {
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

    private Object get(Object owner, String name) {
        try {
            Field field = owner.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(owner);
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    private void invoke(Object owner, String name) {
        try {
            Method method = owner.getClass().getDeclaredMethod(name);
            method.setAccessible(true);
            method.invoke(owner);
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    private void capture(String name) throws Exception {
        Bitmap image = getInstrumentation().getUiAutomation().takeScreenshot();
        try (FileOutputStream output =
                new FileOutputStream(new File(context.getCacheDir(), name))) {
            image.compress(Bitmap.CompressFormat.PNG, 100, output);
        } finally {
            image.recycle();
        }
    }
}
