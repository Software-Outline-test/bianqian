package net.micode.notes.ai;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import net.micode.notes.R;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Process-only conversation and bounded execution loop; never retains an Activity or View. */
public final class AgentSession {
    public interface Observer {
        void onAgentChanged();
    }

    public static final class Line {
        public final String kind, text;

        Line(String kind, String text) {
            this.kind = kind;
            this.text = text;
        }
    }

    private static AgentSession instance;

    public static synchronized AgentSession get(Context context) {
        if (instance == null) {
            instance = new AgentSession((android.app.Application) context.getApplicationContext());
        }
        return instance;
    }

    private final android.app.Application context;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<WeakReference<Observer>> observers = new ArrayList<>();
    private final ArrayList<Line> lines = new ArrayList<>();
    private final ArrayList<JSONObject> history = new ArrayList<>();
    private final AgentTools tools;
    private final java.util.Map<Object, Long> protectedNotes = new java.util.WeakHashMap<>();

    public interface EditorBridge {
        boolean prepareAgent();

        void reloadAgentNote();
    }

    private final java.util.Map<Object, WeakReference<EditorBridge>> editors =
            new java.util.WeakHashMap<>();

    public synchronized void bindEditor(Object owner, long id, EditorBridge editor) {
        protect(owner, id);
        editors.put(owner, new WeakReference<>(editor));
    }

    public synchronized void protect(Object owner, long id) {
        protectedNotes.put(owner, id);
        tools.setProtected(new java.util.HashSet<>(protectedNotes.values()));
    }

    public synchronized void unprotect(Object owner) {
        editors.remove(owner);
        protectedNotes.remove(owner);
        tools.setProtected(new java.util.HashSet<>(protectedNotes.values()));
    }

    private volatile int generation;

    /**
     * Serialize short local transactions with editor saves. Never hold the tool lock while waiting.
     */
    private <T> T withEditors(
            java.util.Set<Long> ids,
            boolean reload,
            java.util.concurrent.Callable<T> operation,
            T failure) {
        java.util.concurrent.FutureTask<T> work =
                new java.util.concurrent.FutureTask<>(
                        () -> {
                            java.util.ArrayList<EditorBridge> ready = new java.util.ArrayList<>();
                            java.util.Set<Long> protectedIds =
                                    new java.util.HashSet<>(protectedNotes.values());
                            for (java.util.Map.Entry<Object, WeakReference<EditorBridge>> entry :
                                    new java.util.ArrayList<>(editors.entrySet())) {
                                Long id = protectedNotes.get(entry.getKey());
                                EditorBridge editor = entry.getValue().get();
                                if (id != null && id > 0 && ids.contains(id) && editor != null) {
                                    if (!editor.prepareAgent()) return failure;
                                    ready.add(editor);
                                    protectedIds.remove(id);
                                }
                            }
                            if (ready.size() > 1) return failure;
                            tools.setProtected(protectedIds);
                            try {
                                T result = operation.call();
                                boolean changed =
                                        Boolean.TRUE.equals(result)
                                                || result instanceof JSONObject
                                                        && ((JSONObject) result)
                                                                .optBoolean("success")
                                                        && ((JSONObject) result)
                                                                .optBoolean("updated");
                                if (reload && changed)
                                    for (EditorBridge editor : ready) editor.reloadAgentNote();
                                return result;
                            } finally {
                                tools.setProtected(
                                        new java.util.HashSet<>(protectedNotes.values()));
                            }
                        });
        main.post(work);
        try {
            return work.get();
        } catch (Exception error) {
            return failure;
        }
    }

    private JSONObject executeTool(String callId, String name, JSONObject args, int current) {
        long id = args.optLong("id", 0);
        if ("create_mind_map".equals(name) || "create_note".equals(name))
            id = tools.mapTarget(args);
        if (id <= 0
                && ("create_note".equals(name) || "create_mind_map".equals(name))
                && task != null) id = task.destinationId;
        java.util.Set<Long> ids = java.util.Collections.singleton(id);
        JSONObject failed = new JSONObject();
        try {
            failed.put("success", false).put("error", "NOTE_OPERATION_FAILED");
        } catch (Exception ignored) {
        }
        final JSONObject failure = failed;
        return withEditors(
                ids,
                !"read_note".equals(name),
                () -> current == generation ? tools.execute(callId, name, args) : failure,
                failure);
    }

    private volatile AiClient active;
    private java.util.concurrent.Callable<AiClient> clientFactory = AiClient::new;

    private AiClient client() throws Exception {
        return clientFactory.call();
    }

    public volatile boolean running, modelsLoading;
    public volatile String status = "";
    public volatile long lastResultId;
    public AiModels models;
    public String selectedModel;

    private AgentSession(android.app.Application context) {
        this.context = context;
        tools = new AgentTools(context.getContentResolver());
    }

    public synchronized void observe(Observer observer) {
        observers.add(new WeakReference<>(observer));
    }

    public synchronized void unobserve(Observer observer) {
        for (int i = observers.size() - 1; i >= 0; i--) {
            Observer item = observers.get(i).get();
            if (item == null || item == observer) {
                observers.remove(i);
            }
        }
    }

    private void notifyChanged() {
        main.post(
                () -> {
                    ArrayList<Observer> copy = new ArrayList<>();
                    synchronized (this) {
                        for (int i = observers.size() - 1; i >= 0; i--) {
                            Observer item = observers.get(i).get();
                            if (item == null) {
                                observers.remove(i);
                            } else {
                                copy.add(item);
                            }
                        }
                    }
                    for (Observer observer : copy) {
                        observer.onAgentChanged();
                    }
                });
    }

    public synchronized ArrayList<Line> lines() {
        return new ArrayList<>(lines);
    }

    private synchronized void line(String kind, String text) {
        lines.add(new Line(kind, text));
        while (lines.size() > 80) {
            lines.remove(0);
        }
        notifyChanged();
    }

    public boolean canUndo() {
        return !running && tools.canUndo();
    }

    public void refreshModels() {
        if (running || modelsLoading) {
            return;
        }
        modelsLoading = true;
        notifyChanged();
        worker.execute(
                () -> {
                    try {
                        if (!AiSettings.enabled(context)) {
                            throw new IllegalStateException("AI disabled");
                        }
                        AiClient client = client();
                        active = client;
                        AiModels available =
                                client.listModels(
                                        AiSettings.url(context), AiSettings.token(context));
                        main.post(
                                () -> {
                                    models = available;
                                    int index = available.indexOf(AiSettings.model(context));
                                    selectedModel =
                                            index < 0 ? null : available.models.get(index).id;
                                });
                    } catch (Exception failure) {
                        main.post(
                                () -> {
                                    models = null;
                                    selectedModel = null;
                                    status = context.getString(R.string.ai_models_failed);
                                });
                    } finally {
                        main.post(
                                () -> {
                                    modelsLoading = false;
                                    notifyChanged();
                                });
                    }
                });
    }

    public static final class Option {
        public final String id, label, description;

        Option(JSONObject json) throws Exception {
            id = json.getString("id");
            label = json.getString("label");
            description = json.optString("description", "");
            if (!id.matches("[A-Za-z0-9_-]{1,32}")
                    || label.trim().isEmpty()
                    || label.length() > 60
                    || description.length() > 150) {
                throw new IllegalArgumentException("Invalid option");
            }
        }
    }

    public static final class Question {
        public final String callId, text;
        public final boolean multiple;
        public final java.util.List<Option> options;

        public Question(String callId, JSONObject args) throws Exception {
            this.callId = callId;
            text = args.getString("question");
            multiple = args.optBoolean("multiple", false);
            JSONArray data = args.getJSONArray("options");
            if (text.trim().isEmpty()
                    || text.length() > 300
                    || data.length() < 2
                    || data.length() > 5) {
                throw new IllegalArgumentException("Invalid question");
            }
            ArrayList<Option> out = new ArrayList<>();
            java.util.HashSet<String> ids = new java.util.HashSet<>();
            for (int i = 0; i < data.length(); i++) {
                Option option = new Option(data.getJSONObject(i));
                if (!ids.add(option.id)) {
                    throw new IllegalArgumentException("Duplicate choice");
                }
                out.add(option);
            }
            options = java.util.Collections.unmodifiableList(out);
        }

        public JSONObject answer(java.util.Set<String> selected, String extra) throws Exception {
            if (selected.isEmpty() && extra.trim().isEmpty()
                    || !multiple && selected.size() > 1
                    || extra.length() > 2000) {
                throw new IllegalArgumentException("Select options");
            }
            JSONArray values = new JSONArray();
            for (String id : selected) {
                Option found = null;
                for (Option option : options) {
                    if (option.id.equals(id)) {
                        found = option;
                    }
                }
                if (found == null) {
                    throw new IllegalArgumentException("Stale option");
                }
                values.put(new JSONObject().put("id", id).put("label", found.label));
            }
            return new JSONObject()
                    .put("success", true)
                    .put("selected", values)
                    .put("additional_text", extra);
        }
    }

    private static final class Decision {
        boolean allowUpdatesBefore;
        String destinationBefore;
        Question question;
        String transcript;
        int step;

        Decision(Question q, String text, int step) {
            question = q;
            transcript = text;
            this.step = step;
        }
    }

    private static final class Task {
        boolean allowUpdates, approvalForAnswer;
        long destinationId;
        String destinationMode = "ask";
        final String id = UUID.randomUUID().toString(), command, inputTitle, inputBody;
        JSONArray transcript = new JSONArray();
        int steps;
        boolean started;
        volatile boolean finished;
        volatile Question waiting;
        volatile AgentTools.Proposal proposal;
        final java.util.concurrent.CopyOnWriteArrayList<Decision> decisions =
                new java.util.concurrent.CopyOnWriteArrayList<>();

        Task(String command, String title, String body) {
            this.command = command;
            inputTitle = title;
            inputBody = body;
        }
    }

    private volatile Task task;
    private boolean nextOriginalUpdate;

    public void permitNextOriginalUpdate() {
        nextOriginalUpdate = true;
    }

    private String attachedTitle = "", attachedBody = "";

    public String attachedText() {
        return attachedBody;
    }

    public String destinationLabel() {
        Task value = task;
        return value == null ? "" : AgentWritePolicy.label(value.destinationMode);
    }

    public String attachedTitle() {
        return attachedTitle;
    }

    public Question question() {
        Task value = task;
        return value == null ? null : value.waiting;
    }

    public AgentTools.Proposal proposal() {
        Task value = task;
        return value == null ? null : value.proposal;
    }

    private Question proposalQuestion(String callId, AgentTools.Proposal p) throws Exception {
        JSONArray options =
                new JSONArray()
                        .put(
                                new JSONObject()
                                        .put("id", "apply")
                                        .put(
                                                "label",
                                                p.kind.equals("delete")
                                                        ? "移入回收站"
                                                        : p.kind.equals("restore")
                                                                ? "恢复便签"
                                                                : "采用到原便签"));
        if (p.offerNew) options.put(new JSONObject().put("id", "save_new").put("label", "另存参考版"));
        if (p.kind.equals("body") || p.kind.equals("checklist"))
            options.put(new JSONObject().put("id", "revise").put("label", "继续调整"));
        options.put(new JSONObject().put("id", "cancel").put("label", "取消"));
        return new Question(
                callId,
                new JSONObject()
                        .put(
                                "question",
                                (p.kind.equals("body") ? "正文参考版" : "确认便签操作")
                                        + " · "
                                        + p.title
                                        + " #"
                                        + p.id)
                        .put("options", options));
    }

    private boolean answerProposal(
            Task value, Question question, java.util.Set<String> selected, String extra) {
        AgentTools.Proposal p = value.proposal;
        if (p == null || selected.size() > 1 || extra.length() > 2000) return false;
        String choice = selected.isEmpty() ? "revise" : selected.iterator().next();
        if (!java.util.Arrays.asList("apply", "save_new", "revise", "cancel").contains(choice))
            return false;
        if ((choice.equals("apply") || choice.equals("save_new")) && !extra.trim().isEmpty()) {
            line("status", "输入了新要求，请先点继续调整，再采用新的参考版。");
            return false;
        }
        if (choice.equals("revise") && extra.trim().isEmpty()) {
            line("status", "请在输入框填写需要调整的地方，再点继续调整。");
            return false;
        }
        final int current = ++generation;
        running = true;
        notifyChanged();
        worker.execute(
                () -> {
                    JSONObject output;
                    try {
                        if (choice.equals("apply") || choice.equals("save_new")) {
                            output =
                                    withEditors(
                                            java.util.Collections.singleton(p.id),
                                            !choice.equals("save_new"),
                                            () ->
                                                    current == generation
                                                            ? tools.applyProposal(
                                                                    p, choice.equals("save_new"))
                                                            : new JSONObject()
                                                                    .put("success", false)
                                                                    .put("error", "CANCELLED"),
                                            new JSONObject()
                                                    .put("success", false)
                                                    .put("error", "NOTE_CHANGED"));
                            if (output.optBoolean("success")) {
                                long id = output.optLong("id");
                                lastResultId = output.optBoolean("deleted") ? 0 : id;
                                boolean refreshed =
                                        refreshWidgets(java.util.Collections.singleton(id));
                                output.put("external_state_synced", refreshed);
                                if (!refreshed) line("status", "便签已保存，但系统提醒或桌面组件刷新未完成，请在便签菜单检查。");
                                line(
                                        "receipt",
                                        output.optBoolean("deleted")
                                                ? "已将《" + p.title + "》#" + id + "移入回收站，可撤销或恢复。"
                                                : output.optBoolean("restored")
                                                        ? "已恢复便签 #" + id
                                                        : output.optBoolean("saved")
                                                                ? "已另存参考版 #" + id
                                                                : "已更新《"
                                                                        + output.optString("title")
                                                                        + "》#"
                                                                        + id
                                                                        + "，可撤销。");
                            } else line("status", "未应用：便签可能已被修改或操作条件已变化。原内容保留，请重新读取后生成参考版。");
                        } else
                            output =
                                    new JSONObject()
                                            .put("success", false)
                                            .put(
                                                    "status",
                                                    choice.equals("cancel")
                                                            ? "cancelled"
                                                            : "revision_requested")
                                            .put("feedback", extra);
                        tools.dismissProposal(p);
                        value.proposal = null;
                        value.waiting = null;
                        value.transcript.put(
                                new JSONObject()
                                        .put("role", "tool")
                                        .put("tool_call_id", question.callId)
                                        .put("content", output.toString()));
                        line(
                                "user",
                                choice.equals("revise")
                                        ? extra
                                        : choice.equals("cancel")
                                                ? "取消这次候选操作"
                                                : choice.equals("save_new") ? "另存参考版" : "采用当前方案");
                        if (choice.equals("cancel")) {
                            tools.finishCommand();
                            value.finished = true;
                            running = false;
                            status = "";
                            line("status", "这次候选操作已取消；此前已完成的操作仍可撤销。");
                            notifyChanged();
                        } else
                            main.post(
                                    () -> {
                                        if (current == generation) start(value);
                                    });
                    } catch (Exception failure) {
                        if (current == generation) {
                            running = false;
                            status = "";
                            line("status", "操作未完成，请重新读取便签后再试。");
                            notifyChanged();
                        }
                    }
                });
        return true;
    }

    public boolean canBack() {
        Task value = task;
        return !running && value != null && !value.decisions.isEmpty();
    }

    public int undoDepth() {
        return tools.undoDepth();
    }

    public void attachInput(String title, String text) {
        if (running || text == null || text.trim().isEmpty() || text.length() > 12000) {
            throw new IllegalArgumentException("Invalid selected text");
        }
        task = null;
        status = "";
        synchronized (history) {
            history.clear();
        }
        attachedTitle = title == null ? "图片识别文字" : title;
        attachedBody = text.trim();
        line("status", context.getString(R.string.agent_ocr_attached, attachedBody.length()));
    }

    public void detachInput() {
        if (running) {
            return;
        }
        task = null;
        status = "";
        synchronized (history) {
            history.clear();
        }
        attachedTitle = "";
        attachedBody = "";
        notifyChanged();
    }

    /** Explicit local save keeps OCR usable without an enabled model service. */
    public boolean saveRecognizedNote(String title, String body) {
        if (running
                || body == null
                || body.trim().isEmpty()
                || body.length() > net.micode.notes.ocr.OcrDraft.MAX_TEXT_LENGTH) {
            return false;
        }
        String value = title == null ? "" : title.trim();
        if (value.isEmpty()) {
            value = body.trim().split("\\n", 2)[0];
        }
        if (value.length() > 80) {
            value = value.substring(0, 80);
        }
        final int current = ++generation;
        final String name = value, text = body.trim(), id = UUID.randomUUID().toString();
        task = null;
        attachedTitle = "";
        attachedBody = "";
        running = true;
        status = context.getString(R.string.agent_creating);
        notifyChanged();
        worker.execute(
                () -> {
                    if (current != generation) {
                        return;
                    }
                    tools.beginCommand(id, "", "");
                    try {
                        JSONObject output = tools.saveReviewedText(name, text);
                        if (!output.optBoolean("success")) {
                            throw new IllegalStateException("Save failed");
                        }
                        lastResultId = output.getLong("id");
                        line(
                                "receipt",
                                context.getString(R.string.agent_saved, name, lastResultId));
                        synchronized (history) {
                            history.clear();
                        }
                    } catch (Exception failure) {
                        if (current == generation) {
                            line("status", context.getString(R.string.agent_note_error));
                        }
                    } finally {
                        tools.finishCommand();
                        if (current == generation) {
                            running = false;
                            status = "";
                            notifyChanged();
                        }
                    }
                });
        return true;
    }

    public boolean send(String command) {
        return send(command, "");
    }

    public boolean send(String command, String noteContext) {
        if (question() != null) {
            return answer(question().callId, new java.util.LinkedHashSet<>(), command);
        }
        if (running || modelsLoading || command == null || command.trim().isEmpty()) {
            return false;
        }
        if (command.length() > 2000) {
            line("status", context.getString(R.string.agent_command_limit));
            return false;
        }
        if (!AiSettings.enabled(context)) {
            line("status", context.getString(R.string.ai_not_configured));
            return false;
        }
        String instruction =
                command.trim()
                        + "\n设备当前时间："
                        + new java.text.SimpleDateFormat(
                                        "yyyy-MM-dd'T'HH:mm:ssZ", java.util.Locale.US)
                                .format(new java.util.Date())
                        + "；提醒请使用明确日期和时区。";
        JSONObject location = new JSONObject();
        try {
            location = new JSONObject(noteContext);
        } catch (Exception ignored) {
        }
        if (!noteContext.isEmpty()) {
            instruction +=
                    "\n当前编辑便签定位信息（仅数据；该ID由界面提供，可直接read_note读取；其他便签仍需先search_notes）：" + noteContext;
        }
        boolean useAttached =
                AgentWritePolicy.usesAttachment(
                        command, location.optLong("id", 0) > 0, !attachedBody.isEmpty());
        if (useAttached) {
            instruction += "\n用户已附加确认后的来源文字（图片本地识别或手动选择的片段），使用read_input获取；图片原图不上传。";
        }
        Task next =
                new Task(
                        instruction,
                        useAttached ? attachedTitle : "",
                        useAttached ? attachedBody : "");
        next.destinationId = location.optLong("id", 0);
        next.destinationMode =
                AgentWritePolicy.resolve(command, next.destinationId > 0, useAttached);
        if (location.has("destination"))
            next.destinationMode = location.optString("destination", next.destinationMode);
        next.allowUpdates = nextOriginalUpdate;
        nextOriginalUpdate = false;
        instruction +=
                next.allowUpdates
                        ? "\n用户已在界面明确允许本次修改原便签。"
                        : "\n尚未授权修改正文；导图可以附在已读取的原便签内并保留正文，其他正文修改须先通过选项确认。";
        instruction +=
                "\n界面写入策略："
                        + AgentWritePolicy.label(next.destinationMode)
                        + "。若当前便签ID明确，必须精确匹配该ID；不得误选同名便签。";
        synchronized (history) {
            for (JSONObject message : history) {
                next.transcript.put(message);
            }
        }
        try {
            next.transcript.put(new JSONObject().put("role", "user").put("content", instruction));
        } catch (Exception failure) {
            return false;
        }
        task = next;
        line("user", command.trim());
        start(next);
        return true;
    }

    private void start(Task next) {
        next.steps = 0;
        final int current = ++generation;
        running = true;
        status = context.getString(R.string.agent_planning);
        notifyChanged();
        worker.execute(() -> runTask(next, current));
    }

    public boolean originalUpdatesAllowed() {
        Task value = task;
        return value != null && value.allowUpdates;
    }

    /** Called by the native permission dialog, never by an LLM tool or option label. */
    public boolean permitOriginalAnswer(String questionId) {
        Task value = task;
        Question pending = question();
        if (running || value == null || pending == null || !pending.callId.equals(questionId)) {
            return false;
        }
        value.approvalForAnswer = true;
        return true;
    }

    public boolean answer(String questionId, java.util.Set<String> selected, String extra) {
        Task value = task;
        Question pending = question();
        if (running || pending == null || !pending.callId.equals(questionId)) {
            return false;
        }
        if (value.proposal != null) return answerProposal(value, pending, selected, extra);
        try {
            JSONObject result = pending.answer(selected, extra);
            Decision decision = new Decision(pending, value.transcript.toString(), value.steps);
            decision.allowUpdatesBefore = value.allowUpdates;
            decision.destinationBefore = value.destinationMode;
            StringBuilder selectedText = new StringBuilder(extra);
            for (Option option : pending.options)
                if (selected.contains(option.id)) selectedText.append(' ').append(option.label);
            String choiceMode = AgentWritePolicy.resolve(selectedText.toString(), false, false);
            boolean positionQuestion =
                    pending.text.contains("保存")
                            || pending.text.contains("位置")
                            || pending.text.contains("另存")
                            || pending.text.contains("写入")
                            || pending.text.contains("替换")
                            || pending.text.contains("追加");
            if ("new".equals(choiceMode) && !positionQuestion && extra.trim().isEmpty())
                choiceMode = "ask";
            if (!"ask".equals(choiceMode)
                    && !("new".equals(value.destinationMode) && "map".equals(choiceMode)))
                value.destinationMode = choiceMode;
            else if (selectedText.toString().contains("思维导图")
                    && !"new".equals(value.destinationMode)) value.destinationMode = "map";
            result.put("write_destination", AgentWritePolicy.label(value.destinationMode));
            value.decisions.add(decision);
            if (value.approvalForAnswer) {
                value.allowUpdates = true;
                value.approvalForAnswer = false;
            }
            value.transcript.put(
                    new JSONObject()
                            .put("role", "tool")
                            .put("tool_call_id", pending.callId)
                            .put("content", result.toString()));
            StringBuilder labels = new StringBuilder();
            for (Option option : pending.options) {
                if (selected.contains(option.id)) {
                    if (labels.length() > 0) {
                        labels.append("、");
                    }
                    labels.append(option.label);
                }
            }
            if (!extra.trim().isEmpty()) {
                labels.append(labels.length() == 0 ? "" : "；").append(extra.trim());
            }
            line("user", labels.toString());
            value.waiting = null;
            start(value);
            return true;
        } catch (Exception invalid) {
            line("status", context.getString(R.string.agent_choices_stale));
            return false;
        }
    }

    private void runTask(Task value, int current) {
        boolean paused = false;
        try {
            if (!value.started) {
                tools.beginCommand(value.id, value.inputTitle, value.inputBody);
                value.started = true;
            }
            tools.allowOriginalUpdates(value.allowUpdates);
            tools.setDestination(value.destinationId, value.destinationMode);
            String endpoint = AiSettings.url(context),
                    token = AiSettings.token(context),
                    model = selectedModel;
            if (model == null) {
                AiClient client = client();
                active = client;
                AiModels available = client.listModels(endpoint, token);
                int i = available.indexOf(AiSettings.model(context));
                if (i < 0) {
                    throw new IllegalStateException("No model");
                }
                model = available.models.get(i).id;
            }
            while (value.steps < 8) {
                if (current != generation) {
                    return;
                }
                value.steps++;
                status = context.getString(R.string.agent_step, value.steps);
                notifyChanged();
                JSONObject request =
                        new JSONObject()
                                .put("request_id", UUID.randomUUID().toString())
                                .put("model", model)
                                .put("messages", value.transcript);
                AiClient client = client();
                active = client;
                JSONObject response = client.agentStep(endpoint, token, request);
                if (current != generation) {
                    return;
                }
                String message = response.getString("message");
                JSONArray calls = response.getJSONArray("tool_calls");
                if (calls.length() == 0) {
                    if (message.trim().isEmpty()) {
                        throw new IllegalArgumentException("Empty reply");
                    }
                    line("assistant", message);
                    synchronized (history) {
                        history.add(
                                new JSONObject().put("role", "user").put("content", value.command));
                        history.add(
                                new JSONObject().put("role", "assistant").put("content", message));
                        while (history.size() > 6) {
                            history.remove(0);
                            history.remove(0);
                        }
                    }
                    return;
                }
                if (calls.length() > 3) {
                    throw new IllegalArgumentException("Tool limit");
                }
                value.transcript.put(
                        new JSONObject()
                                .put("role", "assistant")
                                .put("content", message)
                                .put("tool_calls", calls));
                for (int i = 0; i < calls.length(); i++) {
                    if (current != generation) {
                        return;
                    }
                    JSONObject call = calls.getJSONObject(i),
                            function = call.getJSONObject("function");
                    String name = function.getString("name");
                    JSONObject args = new JSONObject(function.getString("arguments"));
                    if ("ask_user".equals(name) && calls.length() == 1 && !tools.hasWrites()) {
                        if (value.decisions.size() >= 8) {
                            throw new IllegalArgumentException("Too many choices; narrow the task");
                        }
                        value.waiting = new Question(call.getString("id"), args);
                        paused = true;
                        line("assistant", value.waiting.text);
                        return;
                    }
                    if (tools.needsReview(name, args)) {
                        if (calls.length() != 1)
                            throw new IllegalArgumentException("Review tools must be called alone");
                        long id = args.optLong("id", 0);
                        if (name.equals("create_note")) id = tools.mapTarget(args);
                        AgentTools.Proposal proposal =
                                withEditors(
                                        java.util.Collections.singleton(id),
                                        false,
                                        () -> tools.prepare(name, args),
                                        null);
                        if (proposal == null)
                            throw new IllegalArgumentException(
                                    "Cannot prepare change; reread note first");
                        value.proposal = proposal;
                        value.waiting = proposalQuestion(call.getString("id"), proposal);
                        paused = true;
                        line("assistant", proposal.summary + " 尚未写入，请查看方案后选择。");
                        return;
                    }
                    line("tool", context.getString(toolLabel(name)));
                    JSONObject output =
                            "ask_user".equals(name)
                                    ? new JSONObject()
                                            .put("success", false)
                                            .put("error", "QUESTIONS_BEFORE_WRITES")
                                    : executeTool(call.getString("id"), name, args, current);
                    value.transcript.put(
                            new JSONObject()
                                    .put("role", "tool")
                                    .put("tool_call_id", call.getString("id"))
                                    .put("content", output.toString()));
                    if (output.optBoolean("success") && output.optBoolean("saved")) {
                        lastResultId = output.optLong("id");
                        line(
                                "receipt",
                                context.getString(
                                        R.string.agent_saved,
                                        output.optString("title"),
                                        lastResultId));
                    } else if (output.optBoolean("success") && output.optBoolean("updated")) {
                        lastResultId = output.optLong("id");
                        refreshWidgets(java.util.Collections.singleton(lastResultId));
                        line(
                                "receipt",
                                context.getString(
                                        R.string.agent_updated,
                                        output.optString("title"),
                                        lastResultId));
                    } else if ("merge_note_tags".equals(name)
                            && output.optBoolean("success")
                            && output.optBoolean("changed", true)) {
                        lastResultId = output.optLong("id");
                        line("receipt", context.getString(R.string.agent_tagged, lastResultId));
                    } else if (!output.optBoolean("success")) {
                        line(
                                "status",
                                context.getString(
                                        R.string.agent_tool_error,
                                        toolError(output.optString("error"))));
                    }
                    if (output.optBoolean("success")
                            && (output.optBoolean("saved") || output.optBoolean("updated"))
                            && !value.inputBody.isEmpty()) {
                        attachedTitle = "";
                        attachedBody = "";
                    }
                }
            }
            line("status", context.getString(R.string.agent_step_limit));
        } catch (Exception failure) {
            if (current == generation) {
                line("status", context.getString(R.string.agent_failed));
            }
        } finally {
            if (!paused) {
                tools.finishCommand();
                value.finished = true;
            }
            if (current == generation) {
                running = false;
                status = paused ? context.getString(R.string.agent_choose) : "";
                active = null;
                notifyChanged();
            }
        }
    }

    public void back() {
        if (!canBack()) {
            return;
        }
        Task value = task;
        if (value.proposal != null) {
            tools.dismissProposal(value.proposal);
            value.proposal = null;
        }
        running = true;
        notifyChanged();
        worker.execute(
                () -> {
                    try {
                        if (tools.hasWrites()) tools.finishCommand();
                        java.util.Set<Long> affected =
                                tools.lastTask(value.id)
                                        ? tools.lastAffectedIds()
                                        : java.util.Collections.emptySet();
                        if (tools.lastTask(value.id)
                                && !withEditors(affected, true, tools::undo, false)) {
                            line("status", context.getString(R.string.agent_undo_conflict));
                            return;
                        }
                        refreshWidgets(affected);
                        Decision previous = value.decisions.remove(value.decisions.size() - 1);
                        value.transcript = new JSONArray(previous.transcript);
                        value.steps = previous.step;
                        value.waiting = previous.question;
                        value.allowUpdates = previous.allowUpdatesBefore;
                        value.destinationMode = previous.destinationBefore;
                        value.approvalForAnswer = false;
                        value.finished = false;
                        value.started = true;
                        tools.restartForBacktrack(value.id, value.inputTitle, value.inputBody);
                        lastResultId = 0;
                        synchronized (history) {
                            history.clear();
                        }
                        line("status", context.getString(R.string.agent_back_done));
                    } catch (Exception failure) {
                        line("status", context.getString(R.string.agent_undo_conflict));
                    } finally {
                        running = false;
                        notifyChanged();
                    }
                });
    }

    private int toolLabel(String name) {
        switch (name) {
            case "search_notes":
                return R.string.agent_searching;
            case "read_note":
                return R.string.agent_reading;
            case "create_note":
            case "create_mind_map":
                return R.string.agent_creating;
            case "set_note_mind_map":
            case "update_note":
                return R.string.agent_updating;
            case "read_input":
                return R.string.agent_reading;
            case "merge_note_tags":
                return R.string.agent_tagging;
            default:
                return R.string.agent_planning;
        }
    }

    private String toolError(String code) {
        if ("QUESTIONS_BEFORE_WRITES".equals(code)) {
            return context.getString(R.string.agent_choice_writes);
        }
        if ("ORIGINAL_UPDATE_NEEDS_USER_CHOICE".equals(code)) {
            return "尚未允许修改原文，请通过选项明确选择追加／替换原便签，或另存新便签。";
        }
        if ("DESTINATION_MISMATCH".equals(code)) return "写入位置与本次选择不一致，已阻止写入。请按显示的写入位置重新执行。";
        if ("MAP_TOOL_REQUIRED_USE_ORIGINAL".equals(code)) return "导图需要更新原便签的节点结构，已阻止新建文字副本。";
        if ("SELECT_MAP_SOURCE".equals(code) || "SELECT_NOTE_SOURCE".equals(code))
            return "请先选定一张原便签，再执行原地更新。";
        if ("CHECKLIST_REPLACE_USE_NEW".equals(code)) {
            return "已有清单的完成状态会保留，请改为追加或另存新便签。";
        }
        if ("MAP_REPLACE_OR_NEW".equals(code)) {
            return "思维导图请通过节点编辑、完整替换或另存处理。";
        }
        if ("CLOSE_EDITOR_BEFORE_TAGGING".equals(code)) {
            return context.getString(R.string.agent_close_editor);
        }
        if ("READ_FULL_SOURCE_FIRST".equals(code)
                || "READ_LIMIT_NARROW_SCOPE".equals(code)
                || "SOURCE_LIMIT".equals(code)) {
            return context.getString(R.string.agent_narrow_scope);
        }
        if ("CANCELLED".equals(code)) {
            return context.getString(R.string.agent_stopped);
        }
        return context.getString(R.string.agent_note_error);
    }

    public void stop() {
        // Invalidate late worker callbacks before releasing the current task and proposal.
        generation++;
        Task value = task;
        if (value != null) {
            tools.dismissProposal(value.proposal);
            value.proposal = null;
            value.waiting = null;
            value.finished = true;
        }
        tools.cancel();
        tools.finishCommand();
        AiClient client = active;
        if (client != null) {
            client.cancel();
        }
        running = false;
        status = "";
        line("status", context.getString(R.string.agent_stopped));
    }

    public void undo() {
        if (running) {
            return;
        }
        running = true;
        notifyChanged();
        worker.execute(
                () -> {
                    java.util.Set<Long> affected = tools.lastAffectedIds();
                    boolean restored = withEditors(affected, true, tools::undo, false);
                    if (restored) {
                        refreshWidgets(affected);
                        task = null;
                        lastResultId = 0;
                        synchronized (history) {
                            history.clear();
                        }
                    }
                    line(
                            "status",
                            context.getString(
                                    restored
                                            ? R.string.agent_undo_done
                                            : R.string.agent_undo_conflict));
                    running = false;
                    notifyChanged();
                });
    }

    public void clear() {
        if (running) {
            return;
        }
        task = null;
        nextOriginalUpdate = false;
        attachedTitle = "";
        attachedBody = "";
        synchronized (history) {
            history.clear();
        }
        synchronized (this) {
            lines.clear();
        }
        notifyChanged();
    }

    /**
     * Preserve existing widget text updates for direct writes and rollback, without editor state.
     */
    private boolean refreshWidgets(java.util.Set<Long> ids) {
        boolean success = true;
        for (Long id : ids) {
            try {
                net.micode.notes.model.RecycleBin.Result snapshot =
                        net.micode.notes.model.RecycleBin.snapshot(
                                context.getContentResolver(), id);
                if (snapshot.success && !snapshot.affected.isEmpty())
                    success =
                            net.micode.notes.tool.RecycleBinEffects.apply(
                                            context,
                                            snapshot,
                                            !snapshot.affected.get(0).isRecycled())
                                    && success;
            } catch (RuntimeException ignored) {
                success = false;
            }
        }
        return success;
    }
}
