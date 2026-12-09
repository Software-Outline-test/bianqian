package net.micode.notes;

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

import net.micode.notes.ai.AiClient;
import net.micode.notes.ai.AiSettings;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.data.Notes.TextNote;
import net.micode.notes.model.NoteTags;
import net.micode.notes.model.RecycleBin;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.ui.AgentUi;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;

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
        configureLocalAi(false);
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
        for (int i = 0; i < 12000 + 1; i++) {
            longInput.append('测');
        }
        seed("测试4｜超长输入保护", longInput.toString(), NoteTags.REFERENCE, false);
        seedOcrImage();
    }

    public void testConfigureLocalAiOnly() throws Exception {
        if (explicitMode("notes_local_setup")) {
            configureLocalAi(true);
        }
    }

    private void configureLocalAi(boolean verifyGateway) throws Exception {
        File incoming = new File(context.getFilesDir(), "ai-local-setup.json");
        assertTrue("Run scripts/local_ai_device.py first", incoming.isFile());
        try {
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
            String endpoint = config.getString("endpoint");
            String token = config.getString("token");
            assertEquals("https://127.0.0.1:8765", endpoint);
            if (verifyGateway) {
                assertTrue("The gateway did not return a usable text model",
                        new AiClient().listModels(endpoint, token).indexOf("") >= 0);
            }
            String previousModel = AiSettings.model(context);
            AiSettings.save(context, endpoint, token, true);
            if (!previousModel.isEmpty()) {
                AiSettings.selectModel(context, previousModel);
            }
            assertTrue(AiSettings.enabled(context));
            assertTrue("The encrypted gateway credential could not be read",
                    token.equals(AiSettings.token(context)));
        } finally {
            assertTrue(incoming.delete());
        }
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

    public void testLiveChatMindMapPreviewDoesNotWrite() throws Exception {
        if (!explicitMode("notes_live_ai")) return;
        WorkingNote source = WorkingNote.createEmptyNote(context, 0,
                AppWidgetManager.INVALID_APPWIDGET_ID, Notes.TYPE_WIDGET_INVALIDE, 0);
        source.setTitle("导图预览合成测试");
        source.setWorkingText("决策树包含预测和训练。预测从根节点开始，按特征分支，到叶节点得到结果。训练先选择特征，再划分样本，直到满足停止条件。");
        assertTrue(source.saveNote());
        long id = source.getNoteId();
        net.micode.notes.ui.NotesListActivity home = null;
        try {
            net.micode.notes.ai.AgentSession session = net.micode.notes.ai.AgentSession.get(context);
            onMain(session::clear);
            onMain(() -> assertTrue(session.send("请为当前便签生成一张图形思维导图。",
                    "{\"id\":" + id + "}")));
            waitFor(() -> !session.running, 120000);
            boolean found = false;
            for (net.micode.notes.ai.AgentSession.Line line : session.lines()) {
                if (line.mapPreview != null) found = true;
            }
            assertTrue("No graphical preview returned", found);
            assertEquals("", WorkingNote.load(context, id).getMindMap());
            home = (net.micode.notes.ui.NotesListActivity) getInstrumentation().startActivitySync(
                    new Intent(context, net.micode.notes.ui.NotesListActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            final android.app.Activity host = home;
            onMain(() -> AgentUi.toggle(host));
            capture("live-chat-map-preview.png");
        } finally {
            if (home != null) {
                final android.app.Activity host = home;
                onMain(host::finish);
            }
            context.getContentResolver().delete(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, id), null, null);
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
