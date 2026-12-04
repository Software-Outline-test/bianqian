package net.micode.notes.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.Fragment;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import net.micode.notes.R;
import net.micode.notes.ai.AgentSession;
import net.micode.notes.ai.AiModels;
import net.micode.notes.ai.AiSettings;

import java.util.ArrayList;

/** App-local movable/resizable chat window. No draw-over-other-apps permission is needed. */
public final class AgentUi {
    public interface EditorHost extends AgentSession.EditorBridge {

        long agentNoteId();

        String agentNoteTitle();

        String agentNoteBody();

        boolean agentIsChecklist();
    }

    private static final String HOST = "notes_agent_host";

    private AgentUi() {}

    public static void install(Activity activity) {
        if (activity.getFragmentManager().findFragmentByTag(HOST) == null) {
            activity.getFragmentManager().beginTransaction().add(new Host(), HOST).commit();
            activity.getFragmentManager().executePendingTransactions();
        }
    }

    public static void toggle(Activity activity) {
        install(activity);
        ((Host) activity.getFragmentManager().findFragmentByTag(HOST)).toggle();
    }

    public static void openImages(Activity activity) {
        install(activity);
        ((Host) activity.getFragmentManager().findFragmentByTag(HOST)).pickImage();
    }

    public static boolean shortcut(Activity activity, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() != 0) {
            return false;
        }
        SharedPreferences preferences = activity.getSharedPreferences("agent_ui", 0);
        if (matches(event, preferences.getInt("open_key", 0), 0)) {
            toggle(activity);
            return true;
        }
        return false;
    }

    private static boolean matches(KeyEvent event, int choice, int kind) {
        if (kind == 0) {
            return choice == 0
                    ? event.isCtrlPressed() && event.getKeyCode() == KeyEvent.KEYCODE_J
                    : choice == 1
                            ? event.isCtrlPressed() && event.getKeyCode() == KeyEvent.KEYCODE_SPACE
                            : event.isAltPressed() && event.getKeyCode() == KeyEvent.KEYCODE_A;
        }
        if (kind == 1) {
            return event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && (choice == 0
                            ? event.isCtrlPressed()
                            : !event.isShiftPressed() && !event.isCtrlPressed());
        }
        return choice == 0
                ? event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE
                : event.isAltPressed() && event.getKeyCode() == KeyEvent.KEYCODE_Q;
    }

    // Window/avatar geometry uses physical screen coordinates, matching MotionEvent rawX/rawY.
    @android.annotation.SuppressLint("RtlHardcoded")
    public static class Host extends Fragment
            implements AgentSession.Observer, net.micode.notes.ocr.OcrController.Listener {
        private AgentAvatarView avatar;
        private AgentSession session;
        private Dialog dialog;
        private net.micode.notes.ocr.OcrController ocr;
        private boolean reopenAfterPicker;
        private int attemptedRevision = -1, appliedRevision = -1;
        private LinearLayout choices, ocrPanel;
        private EditText ocrText, ocrTitle;
        private TextView sourceLabel, ocrStatus;
        private TextView destination;
        private View actionsRow;
        private String destinationOverride = "";
        private android.widget.ImageView ocrPreview;
        private Button previous, continueChoice;
        private AgentSession.Question renderedQuestion;
        private final java.util.LinkedHashSet<String> selectedChoices =
                new java.util.LinkedHashSet<>();
        private String reviewedText = "";
        private boolean manualText;
        private WindowManager.LayoutParams beforeKeyboard;
        private EditText input;
        private TextView transcript, status;
        private ScrollView scroll;
        private Button send, stop, undo, result;
        private Spinner model;
        private AiModels renderedModels;
        private SharedPreferences preferences;

        @Override
        public void onActivityCreated(Bundle state) {
            super.onActivityCreated(state);
            Activity activity = getActivity();
            session = AgentSession.get(activity);
            preferences = activity.getSharedPreferences("agent_ui", 0);
            ocr =
                    (net.micode.notes.ocr.OcrController)
                            getFragmentManager().findFragmentByTag("agent_ocr_session");
            if (ocr == null) {
                ocr = new net.micode.notes.ocr.OcrController();
                getFragmentManager().beginTransaction().add(ocr, "agent_ocr_session").commit();
            }
            ocr.setListener(this);
            avatar = new AgentAvatarView(activity);
            avatar.setId(R.id.agent_avatar);
            FrameLayout.LayoutParams layout =
                    new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.TOP | Gravity.LEFT);
            layout.leftMargin = preferences.getInt("avatar_x", Math.max(0, width() - dp(80)));
            layout.topMargin = preferences.getInt("avatar_y", Math.max(dp(80), height() - dp(170)));
            clampAvatar(layout);
            ((ViewGroup) activity.getWindow().getDecorView()).addView(avatar, layout);
            avatar.setOnClickListener(view -> toggle());
            attachAvatarDrag();
            session.observe(this);
            onAgentChanged();
        }

        private int dp(int value) {
            return (int) (value * getResources().getDisplayMetrics().density + .5f);
        }

        private int width() {
            return getResources().getDisplayMetrics().widthPixels;
        }

        private int height() {
            return getResources().getDisplayMetrics().heightPixels;
        }

        private void clampAvatar(FrameLayout.LayoutParams layout) {
            layout.leftMargin = Math.max(0, Math.min(layout.leftMargin, width() - dp(64)));
            layout.topMargin = Math.max(dp(32), Math.min(layout.topMargin, height() - dp(100)));
        }

        private void attachAvatarDrag() {
            avatar.setOnTouchListener(
                    new View.OnTouchListener() {
                        float x, y;
                        int left, top;
                        boolean moved;

                        public boolean onTouch(View view, MotionEvent event) {
                            FrameLayout.LayoutParams layout =
                                    (FrameLayout.LayoutParams) view.getLayoutParams();
                            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                                x = event.getRawX();
                                y = event.getRawY();
                                left = layout.leftMargin;
                                top = layout.topMargin;
                                moved = false;
                                return true;
                            }
                            if (event.getAction() == MotionEvent.ACTION_MOVE) {
                                float dx = event.getRawX() - x, dy = event.getRawY() - y;
                                if (Math.abs(dx) + Math.abs(dy) > dp(7)) {
                                    moved = true;
                                }
                                if (moved) {
                                    layout.leftMargin = left + (int) dx;
                                    layout.topMargin = top + (int) dy;
                                    clampAvatar(layout);
                                    view.setLayoutParams(layout);
                                }
                                return true;
                            }
                            if (event.getAction() == MotionEvent.ACTION_UP) {
                                preferences
                                        .edit()
                                        .putInt("avatar_x", layout.leftMargin)
                                        .putInt("avatar_y", layout.topMargin)
                                        .apply();
                                if (!moved) {
                                    view.performClick();
                                }
                                return true;
                            }
                            return true;
                        }
                    });
        }

        public void toggle() {
            if (dialog != null && dialog.isShowing()) {
                dialog.dismiss();
                return;
            }
            if (getActivity() instanceof EditorHost
                    && !((EditorHost) getActivity()).prepareAgent()) {
                return;
            }
            protectEditor();
            showPanel();
        }

        private void protectEditor() {
            if (session != null && getActivity() instanceof EditorHost) {
                session.bindEditor(
                        this,
                        ((EditorHost) getActivity()).agentNoteId(),
                        (EditorHost) getActivity());
            }
        }

        @Override
        public void onResume() {
            super.onResume();
            protectEditor();
            if (ocr != null) {
                ocr.setListener(this);
                onOcrStateChanged();
            }
            if (reopenAfterPicker) {
                reopenAfterPicker = false;
                showPanel();
            }
        }

        private Button button(int text) {
            Button button = new Button(getActivity());
            button.setText(text);
            button.setTextSize(12);
            button.setAllCaps(false);
            button.setMinWidth(0);
            button.setMinimumWidth(0);
            return button;
        }

        private LinearLayout vertical() {
            LinearLayout layout = new LinearLayout(getActivity());
            layout.setOrientation(LinearLayout.VERTICAL);
            return layout;
        }

        private void showPanel() {
            Activity activity = getActivity();
            if (activity == null || activity.isFinishing()) {
                return;
            }
            dialog = new Dialog(activity);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setCanceledOnTouchOutside(false);
            FrameLayout outer = new FrameLayout(activity);
            outer.setId(R.id.agent_panel);
            LinearLayout content = vertical();
            content.setPadding(dp(10), dp(6), dp(10), dp(22));
            GradientDrawable background = new GradientDrawable();
            background.setColor(Color.rgb(255, 252, 244));
            background.setCornerRadius(dp(16));
            background.setStroke(dp(1), Color.rgb(191, 154, 96));
            content.setBackground(background);
            outer.addView(content, new FrameLayout.LayoutParams(-1, -1));
            LinearLayout header = new LinearLayout(activity);
            TextView title = new TextView(activity);
            title.setText(R.string.agent_title);
            title.setTextSize(18);
            title.setGravity(Gravity.CENTER_VERTICAL);
            title.setContentDescription(getString(R.string.agent_drag));
            header.addView(title, new LinearLayout.LayoutParams(0, dp(40), 1));
            Button options = new Button(activity);
            options.setText("⋯");
            options.setContentDescription("管家设置与模型");
            options.setMinWidth(0);
            options.setMinimumWidth(0);
            header.addView(options, new LinearLayout.LayoutParams(dp(42), dp(40)));
            Button minimize = button(R.string.agent_minimize);
            header.addView(minimize, new LinearLayout.LayoutParams(dp(54), dp(40)));
            minimize.setOnClickListener(view -> dialog.dismiss());
            content.addView(header);
            TextView hint = new TextView(activity);
            hint.setText(R.string.agent_hint);
            hint.setTextSize(11);
            content.addView(hint);
            LinearLayout modelRow = new LinearLayout(activity);
            model = new Spinner(activity);
            modelRow.addView(model, new LinearLayout.LayoutParams(0, dp(36), 1));
            Button refresh = button(R.string.agent_refresh);
            modelRow.addView(refresh, new LinearLayout.LayoutParams(dp(50), dp(36)));
            refresh.setOnClickListener(view -> session.refreshModels());
            content.addView(modelRow);
            modelRow.setVisibility(View.GONE);
            model.setOnItemSelectedListener(
                    new android.widget.AdapterView.OnItemSelectedListener() {
                        public void onNothingSelected(android.widget.AdapterView<?> parent) {}

                        public void onItemSelected(
                                android.widget.AdapterView<?> parent,
                                View view,
                                int position,
                                long id) {
                            if (session.models != null
                                    && position >= 0
                                    && position < session.models.models.size()) {
                                AiModels.Model chosen = session.models.models.get(position);
                                if (chosen.selectable) {
                                    session.selectedModel = chosen.id;
                                    AiSettings.selectModel(activity, chosen.id);
                                }
                            }
                        }
                    });
            LinearLayout toolsRow = new LinearLayout(activity);
            Button functions = button(R.string.agent_tasks), photos = button(R.string.agent_photos);
            photos.setId(R.id.agent_image);
            previous = button(R.string.agent_previous);
            previous.setId(R.id.agent_previous);
            for (Button item : new Button[] {functions, photos, previous}) {
                toolsRow.addView(item, new LinearLayout.LayoutParams(0, dp(36), 1));
            }
            content.addView(toolsRow);
            functions.setOnClickListener(view -> showFunctions());
            photos.setOnClickListener(view -> pickImage());
            previous.setOnClickListener(view -> session.back());
            sourceLabel = new TextView(activity);
            sourceLabel.setId(R.id.agent_source);
            sourceLabel.setTextSize(11);
            content.addView(sourceLabel);
            destination = new TextView(activity);
            destination.setTextSize(11);
            destination.setPadding(dp(4), dp(4), dp(4), dp(4));
            destination.setContentDescription("选择写入位置");
            content.addView(destination);
            destination.setOnClickListener(
                    v -> {
                        if (session.running || session.question() != null) return;
                        String[] modes = {"", "new", "append", "replace"};
                        new AlertDialog.Builder(activity)
                                .setTitle("本次写入位置")
                                .setItems(
                                        new String[] {"自动：按功能选择", "另存新便签", "追加到原便签", "替换原便签正文"},
                                        (d, which) -> {
                                            destinationOverride = modes[which];
                                            updateDestination();
                                        })
                                .show();
                    });
            sourceLabel.setOnClickListener(
                    view -> {
                        if (!session.running && !session.attachedText().isEmpty()) {
                            new AlertDialog.Builder(activity)
                                    .setMessage("移除当前附加的识别文字？")
                                    .setNegativeButton(android.R.string.cancel, null)
                                    .setPositiveButton(
                                            android.R.string.ok, (d, w) -> session.detachInput())
                                    .show();
                        }
                    });
            scroll = new ScrollView(activity);
            transcript = new TextView(activity);
            transcript.setId(R.id.agent_transcript);
            transcript.setTextSize(14);
            transcript.setTextIsSelectable(true);
            transcript.setPadding(dp(4), dp(8), dp(4), dp(8));
            LinearLayout chat = vertical();
            chat.addView(transcript);
            choices = vertical();
            choices.setId(R.id.agent_choices);
            chat.addView(choices);
            ocrPanel = vertical();
            ocrStatus = new TextView(activity);
            ocrStatus.setTextSize(12);
            ocrPanel.addView(ocrStatus);
            ocrPreview = new android.widget.ImageView(activity);
            ocrPreview.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            ocrPanel.addView(ocrPreview, new LinearLayout.LayoutParams(-1, dp(90)));
            ocrTitle = new EditText(activity);
            ocrTitle.setSingleLine(true);
            ocrTitle.setHint("便签标题（可选）");
            ocrTitle.setTextSize(14);
            ocrTitle.setFilters(
                    new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(80)});
            ocrPanel.addView(ocrTitle);
            ocrText = new EditText(activity);
            ocrText.setId(R.id.agent_ocr_text);
            ocrText.setTextSize(14);
            ocrText.setMaxLines(5);
            ocrText.setInputType(
                    android.text.InputType.TYPE_CLASS_TEXT
                            | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            ocrText.setFilters(
                    new android.text.InputFilter[] {
                        new android.text.InputFilter.LengthFilter(
                                net.micode.notes.ocr.OcrDraft.MAX_TEXT_LENGTH)
                    });
            ocrPanel.addView(ocrText);
            ocrText.setText(reviewedText);
            ocrText.addTextChangedListener(
                    new android.text.TextWatcher() {
                        public void beforeTextChanged(
                                CharSequence text, int start, int count, int after) {}

                        public void onTextChanged(
                                CharSequence text, int start, int before, int count) {
                            reviewedText = text.toString();
                        }

                        public void afterTextChanged(android.text.Editable text) {}
                    });
            LinearLayout ocrActions = new LinearLayout(activity);
            Button use = button(R.string.agent_continue);
            use.setText("采用文字");
            use.setId(R.id.agent_ocr_use);
            Button retry = button(R.string.agent_refresh);
            retry.setText("重新识别");
            ocrActions.addView(use, new LinearLayout.LayoutParams(0, dp(40), 1));
            ocrActions.addView(retry, new LinearLayout.LayoutParams(0, dp(40), 1));
            ocrPanel.addView(ocrActions);
            Button saveRaw = new Button(activity);
            saveRaw.setText(R.string.agent_ocr_save_text);
            saveRaw.setAllCaps(false);
            saveRaw.setTextSize(12);
            saveRaw.setId(R.id.agent_ocr_save);
            ocrPanel.addView(saveRaw);
            saveRaw.setOnClickListener(
                    view -> {
                        if (ocr.isBusy()
                                || !session.saveRecognizedNote(
                                        ocrTitle.getText().toString(),
                                        ocrText.getText().toString())) {
                            ocrText.setError("请先完成识别，填写有效文字后再保存。");
                        } else {
                            ocrPanel.setVisibility(View.GONE);
                        }
                    });
            use.setOnClickListener(
                    view -> {
                        if (session.running || ocr.isBusy()) {
                            return;
                        }
                        try {
                            session.attachInput(
                                    ocrTitle.getText().toString().trim().isEmpty()
                                            ? "图片识别文字"
                                            : ocrTitle.getText().toString(),
                                    ocrText.getText().toString());
                            ocrPanel.setVisibility(View.GONE);
                            input.setText("把附加的图片识别文字整理成便签，先让我选择输出格式。");
                        } catch (IllegalArgumentException invalid) {
                            ocrText.setError("请先识别或填写文字，最多12000字；完整整理建议在3000字内。");
                        }
                    });
            retry.setOnClickListener(
                    view -> {
                        if (!ocr.isBusy()) {
                            ocr.recognize();
                        }
                    });
            chat.addView(ocrPanel);
            scroll.addView(chat);
            content.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            status = new TextView(activity);
            status.setTextSize(11);
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            content.addView(status);
            LinearLayout actions = new LinearLayout(activity);
            Button settings = button(R.string.agent_service),
                    keys = button(R.string.agent_shortcuts);
            undo = button(R.string.agent_undo);
            undo.setContentDescription(getString(R.string.ai_undo));
            result = button(R.string.agent_result);
            for (Button item : new Button[] {undo, result}) {
                actions.addView(item, new LinearLayout.LayoutParams(0, dp(36), 1));
            }
            content.addView(actions);
            actionsRow = actions;
            settings.setOnClickListener(
                    view -> {
                        if (session.running) {
                            session.stop();
                        }
                        AiSettings.show(
                                activity,
                                () -> {
                                    session.clear();
                                    session.models = null;
                                    session.refreshModels();
                                });
                    });
            keys.setOnClickListener(view -> showShortcuts());
            options.setOnClickListener(
                    view -> {
                        android.widget.PopupMenu menu =
                                new android.widget.PopupMenu(activity, options);
                        menu.getMenu().add(0, 1, 0, "模型与刷新");
                        menu.getMenu().add(0, 2, 1, "服务设置");
                        menu.getMenu().add(0, 3, 2, "快捷键");
                        menu.setOnMenuItemClickListener(
                                item -> {
                                    if (item.getItemId() == 1)
                                        modelRow.setVisibility(
                                                modelRow.getVisibility() == View.VISIBLE
                                                        ? View.GONE
                                                        : View.VISIBLE);
                                    else if (item.getItemId() == 2) settings.performClick();
                                    else keys.performClick();
                                    return true;
                                });
                        menu.show();
                    });
            undo.setOnClickListener(view -> session.undo());
            result.setOnClickListener(
                    view -> {
                        if (session.lastResultId > 0) {
                            dialog.dismiss();
                            if (activity instanceof EditorHost
                                    && ((EditorHost) activity).agentNoteId()
                                            == session.lastResultId) return;
                            activity.startActivity(
                                    new Intent(activity, NoteEditActivity.class)
                                            .setAction(Intent.ACTION_VIEW)
                                            .putExtra(Intent.EXTRA_UID, session.lastResultId));
                        }
                    });
            LinearLayout composer = new LinearLayout(activity);
            input = new EditText(activity);
            input.addTextChangedListener(
                    new android.text.TextWatcher() {
                        public void beforeTextChanged(
                                CharSequence s, int start, int count, int after) {}

                        public void onTextChanged(
                                CharSequence s, int start, int before, int count) {
                            updateDestination();
                        }

                        public void afterTextChanged(android.text.Editable value) {}
                    });
            input.setId(R.id.agent_input);
            input.setHint(R.string.agent_input_hint);
            input.setTextSize(14);
            input.setMaxLines(3);
            input.setInputType(
                    android.text.InputType.TYPE_CLASS_TEXT
                            | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            composer.addView(input, new LinearLayout.LayoutParams(0, dp(54), 1));
            send = button(R.string.agent_send);
            send.setId(R.id.agent_send);
            composer.addView(send, new LinearLayout.LayoutParams(dp(54), dp(54)));
            stop = button(R.string.agent_stop);
            stop.setId(R.id.agent_stop);
            composer.addView(stop, new LinearLayout.LayoutParams(dp(48), dp(54)));
            content.addView(composer);
            send.setOnClickListener(view -> send());
            stop.setOnClickListener(view -> session.stop());
            TextView resize = new TextView(activity);
            resize.setId(R.id.agent_resize);
            resize.setText("◢");
            resize.setTextSize(20);
            resize.setGravity(Gravity.CENTER);
            resize.setContentDescription(getString(R.string.agent_resize));
            outer.addView(
                    resize,
                    new FrameLayout.LayoutParams(dp(30), dp(24), Gravity.BOTTOM | Gravity.RIGHT));
            dialog.setContentView(outer);
            dialog.setOnKeyListener(
                    (d, key, event) -> {
                        if (event.getAction() != KeyEvent.ACTION_DOWN
                                || event.getRepeatCount() != 0) {
                            return false;
                        }
                        if (matches(event, preferences.getInt("open_key", 0), 0)
                                || matches(event, preferences.getInt("close_key", 0), 2)) {
                            dialog.dismiss();
                            return true;
                        }
                        if (matches(event, preferences.getInt("send_key", 0), 1)) {
                            send();
                            return true;
                        }
                        return false;
                    });
            dialog.show();
            Window window = dialog.getWindow();
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
            window.setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                            | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            WindowManager.LayoutParams layout = window.getAttributes();
            layout.gravity = Gravity.TOP | Gravity.LEFT;
            layout.width = preferences.getInt("panel_w", dp(330));
            layout.height = preferences.getInt("panel_h", dp(480));
            layout.x = preferences.getInt("panel_x", Math.max(0, width() - layout.width - dp(12)));
            layout.y = preferences.getInt("panel_y", dp(80));
            bound(layout);
            window.setAttributes(layout);
            beforeKeyboard = null;
            android.view.ViewTreeObserver.OnGlobalLayoutListener keyboardListener =
                    () -> fitKeyboard(window);
            outer.getViewTreeObserver().addOnGlobalLayoutListener(keyboardListener);
            outer.setOnApplyWindowInsetsListener(
                    (view, insets) -> {
                        view.post(() -> fitKeyboard(window));
                        return insets;
                    });
            // Legacy floating windows can change their visible frame without a layout callback
            // when the IME closes. Check only while this app-local panel is showing.
            Runnable keyboardCheck =
                    new Runnable() {
                        @Override
                        public void run() {
                            if (dialog != null
                                    && dialog.isShowing()
                                    && dialog.getWindow() == window) {
                                fitKeyboard(window);
                                outer.postDelayed(this, 250);
                            }
                        }
                    };
            outer.post(keyboardCheck);
            dialog.setOnDismissListener(
                    ignored -> {
                        if (outer.getViewTreeObserver().isAlive()) {
                            outer.getViewTreeObserver()
                                    .removeOnGlobalLayoutListener(keyboardListener);
                        }
                        outer.removeCallbacks(keyboardCheck);
                        beforeKeyboard = null;
                    });
            attachWindowDrag(title, false);
            attachWindowDrag(resize, true);
            renderedModels = null;
            renderedQuestion = null;
            onAgentChanged();
            onOcrStateChanged();
            if (session.models == null && !session.running) {
                session.refreshModels();
            }
        }

        private void send() {
            send(false);
        }

        private String writeMode() {
            String mode =
                    destinationOverride.isEmpty()
                            ? net.micode.notes.ai.AgentWritePolicy.resolve(
                                    input == null ? "" : input.getText().toString(),
                                    getActivity() instanceof EditorHost,
                                    !session.attachedText().isEmpty())
                            : destinationOverride;
            return mode;
        }

        private void updateDestination() {
            if (destination == null || session == null) return;
            String label = net.micode.notes.ai.AgentWritePolicy.label(writeMode());
            if (getActivity() instanceof EditorHost
                    && ((EditorHost) getActivity()).agentIsChecklist()
                    && "replace".equals(writeMode())) label = "保留勾选状态 · 发送时选择追加或另存";
            if (destinationOverride.isEmpty()
                    && input != null
                    && input.length() == 0
                    && !session.destinationLabel().isEmpty()) label = session.destinationLabel();
            destination.setText(getString(R.string.agent_destination, label));
        }

        private void send(boolean originalApproved) {
            if (input == null || session.running || session.modelsLoading) {
                return;
            }
            String command = input.getText().toString();
            String lower = command.toLowerCase(java.util.Locale.ROOT);
            String mode = writeMode();
            if (session.question() == null
                    && mode.equals("replace")
                    && getActivity() instanceof EditorHost
                    && ((EditorHost) getActivity()).agentIsChecklist()
                    && (command.contains("整理") || command.contains("润色"))) {
                new AlertDialog.Builder(getActivity())
                        .setTitle("保留已勾选的事项")
                        .setMessage("整篇整理清单时，选择追加结果或另存；修改单个事项可直接说明行号和要求。")
                        .setNegativeButton("取消", null)
                        .setNeutralButton(
                                "另存新便签",
                                (d, w) -> {
                                    destinationOverride = "new";
                                    send(true);
                                })
                        .setPositiveButton(
                                "追加到原清单",
                                (d, w) -> {
                                    destinationOverride = "append";
                                    send(true);
                                })
                        .show();
                return;
            }
            boolean original = "replace".equals(mode) || "append".equals(mode);
            boolean forbidden =
                    command.contains("不要替换")
                            || command.contains("不要修改")
                            || command.contains("不修改")
                            || command.contains("禁止修改");
            boolean appendCurrent = "append".equals(mode);
            AgentSession.Question question = session.question();
            if (question != null) {
                submitChoice(
                        question,
                        new java.util.LinkedHashSet<>(selectedChoices),
                        input.getText().toString());
                return;
            }
            String noteContext = "";
            try {
                noteContext = new org.json.JSONObject().put("destination", mode).toString();
            } catch (org.json.JSONException ignored) {
            }
            if (getActivity() instanceof EditorHost) {
                EditorHost editor = (EditorHost) getActivity();
                if (!editor.prepareAgent()) {
                    return;
                }
                protectEditor();
                try {
                    noteContext =
                            new org.json.JSONObject()
                                    .put("id", editor.agentNoteId())
                                    .put("title", editor.agentNoteTitle())
                                    .put("destination", mode)
                                    .toString();
                } catch (org.json.JSONException impossible) {
                    return;
                }
            }
            if (original && (originalApproved || appendCurrent) && !forbidden)
                session.permitNextOriginalUpdate();
            if (session.send(input.getText().toString(), noteContext)) {
                destinationOverride = "";
                input.setText("");
            }
        }

        private void bound(WindowManager.LayoutParams layout) {
            layout.width =
                    Math.max(Math.min(dp(260), width()), Math.min(layout.width, width() - dp(8)));
            layout.height =
                    Math.max(
                            Math.min(dp(320), height() - dp(60)),
                            Math.min(layout.height, height() - dp(60)));
            layout.x = Math.max(0, Math.min(layout.x, width() - layout.width));
            layout.y = Math.max(0, Math.min(layout.y, height() - layout.height - dp(24)));
        }

        /** Fixed-size floating windows need an explicit IME bound in addition to adjustResize. */
        private void fitKeyboard(Window window) {
            if (dialog == null || !dialog.isShowing()) {
                return;
            }
            android.graphics.Rect visible = new android.graphics.Rect();
            // Use the full Activity frame; a resized floating window reports its own clipped frame.
            getActivity().getWindow().getDecorView().getWindowVisibleDisplayFrame(visible);
            boolean keyboardVisible = height() - visible.bottom > dp(150);
            int availableHeight = visible.height();
            WindowManager.LayoutParams layout = window.getAttributes();
            if (keyboardVisible) {
                if (beforeKeyboard == null) {
                    beforeKeyboard = new WindowManager.LayoutParams();
                    beforeKeyboard.copyFrom(layout);
                }
                int available = Math.max(dp(100), availableHeight - dp(4));
                int newHeight = Math.min(beforeKeyboard.height, available);
                int newY = Math.max(0, Math.min(beforeKeyboard.y, available - newHeight));
                if (layout.height != newHeight || layout.y != newY) {
                    layout.height = newHeight;
                    layout.y = newY;
                    window.setAttributes(layout);
                }
            } else if (beforeKeyboard != null) {
                layout.copyFrom(beforeKeyboard);
                beforeKeyboard = null;
                bound(layout);
                window.setAttributes(layout);
            }
        }

        private void attachWindowDrag(View handle, boolean resizing) {
            handle.setOnTouchListener(
                    new View.OnTouchListener() {
                        float x, y;
                        int left, top, w, h;

                        public boolean onTouch(View view, MotionEvent event) {
                            if (dialog == null || !dialog.isShowing()) {
                                return false;
                            }
                            Window window = dialog.getWindow();
                            WindowManager.LayoutParams layout = window.getAttributes();
                            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                                x = event.getRawX();
                                y = event.getRawY();
                                left = layout.x;
                                top = layout.y;
                                w = layout.width;
                                h = layout.height;
                                return true;
                            }
                            if (event.getAction() == MotionEvent.ACTION_MOVE) {
                                int dx = (int) (event.getRawX() - x),
                                        dy = (int) (event.getRawY() - y);
                                if (resizing) {
                                    layout.width = w + dx;
                                    layout.height = h + dy;
                                } else {
                                    layout.x = left + dx;
                                    layout.y = top + dy;
                                }
                                bound(layout);
                                window.setAttributes(layout);
                                return true;
                            }
                            if (event.getAction() == MotionEvent.ACTION_UP) {
                                WindowManager.LayoutParams saved = layout;
                                if (beforeKeyboard != null) {
                                    beforeKeyboard.x = layout.x;
                                    beforeKeyboard.y = layout.y;
                                    beforeKeyboard.width = layout.width;
                                    if (resizing) {
                                        beforeKeyboard.height = layout.height;
                                    }
                                    saved = beforeKeyboard;
                                }
                                preferences
                                        .edit()
                                        .putInt("panel_x", saved.x)
                                        .putInt("panel_y", saved.y)
                                        .putInt("panel_w", saved.width)
                                        .putInt("panel_h", saved.height)
                                        .apply();
                                view.performClick();
                                return true;
                            }
                            return true;
                        }
                    });
        }

        private void showShortcuts() {
            String[][] choices = {
                {"Ctrl+J", "Ctrl+Space", "Alt+A"},
                {"Ctrl+Enter", "Enter (Shift+Enter: new line)"},
                {"Esc", "Alt+Q"}
            };
            new AlertDialog.Builder(getActivity())
                    .setTitle(R.string.agent_shortcuts)
                    .setItems(
                            new String[] {
                                getString(R.string.agent_key_open),
                                getString(R.string.agent_key_send),
                                getString(R.string.agent_key_close)
                            },
                            (d, which) -> {
                                String key =
                                        which == 0
                                                ? "open_key"
                                                : which == 1 ? "send_key" : "close_key";
                                new AlertDialog.Builder(getActivity())
                                        .setTitle(R.string.agent_shortcuts)
                                        .setSingleChoiceItems(
                                                choices[which],
                                                preferences.getInt(key, 0),
                                                (selection, index) -> {
                                                    preferences.edit().putInt(key, index).apply();
                                                    selection.dismiss();
                                                })
                                        .show();
                            })
                    .show();
        }

        @Override
        public void onAgentChanged() {
            updateDestination();
            if (avatar != null) {
                avatar.setBusy(session.running);
            }
            if (dialog == null || !dialog.isShowing()) {
                return;
            }
            previous.setEnabled(session.canBack());
            sourceLabel.setText(
                    session.attachedText().isEmpty()
                            ? ""
                            : getString(
                                    R.string.agent_source_label,
                                    session.attachedTitle(),
                                    session.attachedText().length()));
            sourceLabel.setVisibility(session.attachedText().isEmpty() ? View.GONE : View.VISIBLE);
            renderQuestion();
            StringBuilder text = new StringBuilder();
            for (AgentSession.Line line : session.lines()) {
                String label =
                        line.kind.equals("user")
                                ? getString(R.string.agent_you)
                                : line.kind.equals("assistant")
                                        ? getString(R.string.agent_name)
                                        : line.kind.equals("receipt")
                                                ? getString(R.string.agent_receipt)
                                                : getString(R.string.agent_progress);
                text.append(label).append("\n").append(line.text).append("\n\n");
            }
            if (text.length() == 0) {
                text.append(getString(R.string.agent_welcome));
            }
            transcript.setText(text);
            status.setText(
                    session.modelsLoading ? getString(R.string.ai_models_loading) : session.status);
            send.setEnabled(!session.running && !session.modelsLoading);
            stop.setEnabled(session.running || session.question() != null);
            stop.setVisibility(
                    session.running || session.question() != null ? View.VISIBLE : View.GONE);
            undo.setEnabled(session.canUndo());
            undo.setVisibility(session.canUndo() ? View.VISIBLE : View.GONE);
            result.setEnabled(session.lastResultId > 0);
            result.setVisibility(session.lastResultId > 0 ? View.VISIBLE : View.GONE);
            actionsRow.setVisibility(
                    !session.running && (session.canUndo() || session.lastResultId > 0)
                            ? View.VISIBLE
                            : View.GONE);
            previous.setVisibility(session.canBack() ? View.VISIBLE : View.GONE);
            model.setEnabled(!session.running && !session.modelsLoading);
            if (session.models != renderedModels) {
                renderedModels = session.models;
                ArrayList<String> names = new ArrayList<>();
                if (renderedModels != null) {
                    for (AiModels.Model item : renderedModels.models) {
                        names.add(item.toString());
                    }
                }
                ArrayAdapter<String> adapter =
                        new ArrayAdapter<>(
                                getActivity(), android.R.layout.simple_spinner_item, names);
                adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
                model.setAdapter(adapter);
                if (renderedModels != null) {
                    int selected = renderedModels.indexOf(session.selectedModel);
                    if (selected >= 0) {
                        model.setSelection(selected);
                    }
                }
            }
            scroll.post(
                    () -> {
                        if (scroll != null) {
                            if (session.proposal() != null) scroll.scrollTo(0, choices.getTop());
                            else scroll.fullScroll(View.FOCUS_DOWN);
                        }
                    });
        }

        private void renderQuestion() {
            AgentSession.Question question = session.question();
            if (question == renderedQuestion) {
                return;
            }
            renderedQuestion = question;
            selectedChoices.clear();
            choices.removeAllViews();
            if (question == null) {
                choices.setVisibility(View.GONE);
                return;
            }
            choices.setVisibility(View.VISIBLE);
            net.micode.notes.ai.AgentTools.Proposal proposal = session.proposal();
            if (proposal != null) {
                TextView heading = new TextView(getActivity());
                heading.setText(
                        getString(
                                R.string.agent_option_description,
                                question.text,
                                proposal.summary));
                heading.setTextSize(15);
                choices.addView(heading);
                TextView body = new TextView(getActivity());
                body.setTextSize(14);
                body.setTextIsSelectable(true);
                body.setText(proposal.afterText.isEmpty() ? "（空正文）" : proposal.afterText);
                body.setContentDescription("操作参考版");
                LinearLayout compare = new LinearLayout(getActivity());
                Button old = new Button(getActivity());
                old.setText("原文／原状态");
                Button next = new Button(getActivity());
                next.setText("参考版／新状态");
                compare.addView(old, new LinearLayout.LayoutParams(0, -2, 1));
                compare.addView(next, new LinearLayout.LayoutParams(0, -2, 1));
                old.setOnClickListener(
                        v ->
                                body.setText(
                                        proposal.beforeText.isEmpty()
                                                ? "（空正文）"
                                                : proposal.beforeText));
                next.setOnClickListener(
                        v ->
                                body.setText(
                                        proposal.afterText.isEmpty()
                                                ? "（空正文）"
                                                : proposal.afterText));
                choices.addView(compare);
                choices.addView(body);
                for (AgentSession.Option option : question.options) {
                    Button action = new Button(getActivity());
                    action.setText(option.label);
                    choices.addView(action);
                    action.setOnClickListener(
                            v -> {
                                if (session.answer(
                                        question.callId,
                                        new java.util.LinkedHashSet<>(
                                                java.util.Collections.singleton(option.id)),
                                        input.getText().toString())) input.setText("");
                            });
                }
                return;
            }
            TextView title = new TextView(getActivity());
            title.setText(
                    getString(
                            question.multiple
                                    ? R.string.agent_question_multi
                                    : R.string.agent_question_single,
                            question.text));
            title.setTextSize(15);
            choices.addView(title);
            ArrayList<android.widget.CheckBox> boxes = new ArrayList<>();
            for (AgentSession.Option option : question.options) {
                android.widget.CheckBox box = new android.widget.CheckBox(getActivity());
                box.setText(
                        option.description.isEmpty()
                                ? option.label
                                : getString(
                                        R.string.agent_option_description,
                                        option.label,
                                        option.description));
                box.setTextSize(13);
                boxes.add(box);
                choices.addView(box);
                box.setOnCheckedChangeListener(
                        (view, checked) -> {
                            if (checked) {
                                if (!question.multiple) {
                                    for (android.widget.CheckBox other : boxes) {
                                        if (other != box) {
                                            other.setChecked(false);
                                        }
                                    }
                                }
                                selectedChoices.add(option.id);
                            } else {
                                selectedChoices.remove(option.id);
                            }
                            if (continueChoice != null) {
                                continueChoice.setEnabled(!selectedChoices.isEmpty());
                            }
                        });
            }
            continueChoice = button(R.string.agent_continue);
            continueChoice.setId(R.id.agent_continue);
            continueChoice.setEnabled(false);
            continueChoice.setOnClickListener(
                    view ->
                            submitChoice(
                                    question,
                                    new java.util.LinkedHashSet<>(selectedChoices),
                                    input.getText().toString()));
            choices.addView(continueChoice);
        }

        private void submitChoice(
                AgentSession.Question question, java.util.Set<String> selected, String extra) {
            for (AgentSession.Option option : question.options)
                if (selected.contains(option.id) && option.label.contains("追加"))
                    session.permitOriginalAnswer(question.callId);
            if (session.answer(question.callId, selected, extra)) input.setText("");
        }

        private void showFunctions() {
            String[] labels = {
                "整理笔记",
                "生成摘要",
                "润色文字",
                "提取待办",
                "思维导图",
                "分步选项向导",
                "处理选定文字",
                "追加到原文",
                "替换原文",
                "修改内容（参考版）",
                "删除便签（回收站）",
                "恢复便签",
                "管理标题、置顶和标签"
            };
            String source =
                    (getActivity() instanceof EditorHost || session.attachedText().isEmpty())
                            ? (getActivity() instanceof EditorHost ? "当前便签" : "指定便签")
                            : "附加的识别文字";
            String[] prompts = {
                "请整理" + source + "，保留全部事实。",
                "请为" + source + "生成摘要。",
                "请润色" + source + "，保留事实。",
                "请把" + source + "提取为可勾选待办。",
                "请把" + source + "生成可编辑的思维导图。",
                "请帮我处理" + source + "，使用选项让我一步一步选择格式和用途，再执行保存。",
                "",
                "请为" + source + "整理摘要，并追加到原便签，保留原有内容。",
                "请整理" + source + "，先给我正文参考版。",
                "请按我的要求修改" + source + "，先给参考版，暂不写入。",
                "请将" + source + "移入回收站。",
                "请查找回收站中的便签，让我选择要恢复哪张。",
                "请帮我管理" + source + "的标题、置顶和标签，先让我选择要改的属性。"
            };
            new AlertDialog.Builder(getActivity())
                    .setTitle("小笺能帮你做什么")
                    .setItems(
                            labels,
                            (d, index) -> {
                                if (index == 6) {
                                    manualText = true;
                                    reviewedText =
                                            getActivity() instanceof EditorHost
                                                    ? ((EditorHost) getActivity()).agentNoteBody()
                                                    : "";
                                    ocrTitle.setText("选定文字");
                                    ocrText.setText(reviewedText);
                                    ocrStatus.setText("编辑或粘贴要处理的片段，采用前不会交给模型。");
                                    ocrPreview.setVisibility(View.GONE);
                                    ocrPanel.setVisibility(View.VISIBLE);
                                    scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
                                } else {
                                    destinationOverride = "";
                                    input.setText(prompts[index]);
                                }
                            })
                    .show();
        }

        public void pickImage() {
            manualText = false;
            if (session.running) {
                session.stop();
            }
            reopenAfterPicker = true;
            try {
                startActivityForResult(
                        new Intent(Intent.ACTION_OPEN_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("image/*")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                        7201);
            } catch (android.content.ActivityNotFoundException unavailable) {
                reopenAfterPicker = false;
                android.widget.Toast.makeText(
                                getActivity(), "没有可用的图片选择器", android.widget.Toast.LENGTH_LONG)
                        .show();
            }
        }

        @Override
        public void onActivityResult(int request, int result, Intent data) {
            super.onActivityResult(request, result, data);
            if (request == 7201) {
                reopenAfterPicker = true;
                if (result == Activity.RESULT_OK && data != null && data.getData() != null) {
                    appliedRevision = -1;
                    attemptedRevision = -1;
                    reviewedText = "";
                    ocr.load(data.getData());
                }
            }
        }

        @Override
        public void onOcrStateChanged() {
            if (ocr == null || getActivity() == null) {
                return;
            }
            if (manualText) {
                if (dialog != null && dialog.isShowing() && ocrPanel != null) {
                    ocrPanel.setVisibility(View.VISIBLE);
                    ocrPreview.setVisibility(View.GONE);
                }
                return;
            }
            if (ocr.getImage() != null
                    && !ocr.isBusy()
                    && (ocr.getResult() == null || ocr.getResult().isEmpty())
                    && attemptedRevision != ocr.getRevision()) {
                attemptedRevision = ocr.getRevision();
                ocr.recognize();
                return;
            }
            if (dialog == null || !dialog.isShowing() || ocrPanel == null) {
                return;
            }
            boolean visible = ocr.getImage() != null || ocr.isBusy() || !reviewedText.isEmpty();
            ocrPanel.setVisibility(visible ? View.VISIBLE : View.GONE);
            ocrStatus.setText(ocr.getStatus());
            ocrPreview.setVisibility(View.VISIBLE);
            ocrPreview.setImageBitmap(ocr.getImage());
            ocrText.setEnabled(!ocr.isBusy());
            if (ocr.getResult() != null
                    && !ocr.getResult().isEmpty()
                    && appliedRevision != ocr.getRevision()) {
                appliedRevision = ocr.getRevision();
                reviewedText = ocr.getResult();
                ocrText.setText(reviewedText);
            }
        }

        @Override
        public void onPause() {
            if (getActivity() != null && getActivity().isFinishing() && session != null) {
                session.unprotect(this);
            }
            if (ocr != null) {
                ocr.setListener(null);
            }
            if (dialog != null) {
                dialog.dismiss();
            }
            super.onPause();
        }

        @Override
        public void onDestroy() {
            if (ocr != null) {
                ocr.setListener(null);
            }
            if (dialog != null) {
                dialog.dismiss();
                dialog = null;
            }
            if (session != null) {
                session.unobserve(this);
                session.unprotect(this);
            }
            if (avatar != null && avatar.getParent() instanceof ViewGroup) {
                ((ViewGroup) avatar.getParent()).removeView(avatar);
            }
            avatar = null;
            super.onDestroy();
        }
    }
}
