package net.micode.notes.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.Fragment;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import net.micode.notes.R;
import net.micode.notes.ui.agent.AgentPanelStyle;
import net.micode.notes.ui.agent.AgentMapPreviewCard;
import static net.micode.notes.ui.agent.AgentPanelStyle.INK;
import static net.micode.notes.ui.agent.AgentPanelStyle.MUTED_INK;
import net.micode.notes.ai.AgentSession;
import net.micode.notes.ai.AgentQuestion;
import net.micode.notes.ai.AiSettings;

import java.util.ArrayList;

/** App-local movable/resizable chat window. No draw-over-other-apps permission is needed. */
public final class AgentUi {
    public interface EditorHost extends AgentSession.EditorBridge {

        long agentNoteId();

        String agentNoteTitle();

        boolean agentIsChecklist();
    }

    private static final String HOST = "notes_agent_host";
    private static final String PREFERENCES = "agent_ui";
    private static final String ASSISTANT_VISIBLE = "assistant_visible";

    private AgentUi() {}

    public static void install(Activity activity) {
        if (activity.getFragmentManager().findFragmentByTag(HOST) == null) {
            activity.getFragmentManager().beginTransaction().add(new Host(), HOST).commit();
            activity.getFragmentManager().executePendingTransactions();
        }
    }

    public static void toggle(Activity activity) {
        if (!isAssistantVisible(activity)) {
            activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                    .edit().putBoolean(ASSISTANT_VISIBLE, true).apply();
        }
        install(activity);
        ((Host) activity.getFragmentManager().findFragmentByTag(HOST)).toggle();
    }

    public static boolean isAssistantVisible(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .getBoolean(ASSISTANT_VISIBLE, true);
    }

    public static int visibilityMenuTitle(Context context) {
        return isAssistantVisible(context)
                ? R.string.agent_hide_assistant : R.string.agent_show_assistant;
    }

    /** Changes presentation only; summoning the avatar never opens chat or sends a request. */
    public static void toggleAssistantVisibility(Activity activity) {
        activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .edit().putBoolean(ASSISTANT_VISIBLE, !isAssistantVisible(activity)).apply();
        install(activity);
    }

    public static boolean shortcut(Activity activity, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() != 0) {
            return false;
        }
        SharedPreferences preferences = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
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
            implements AgentSession.Observer, SharedPreferences.OnSharedPreferenceChangeListener {

        private AgentPanelStyle style;
        private AgentAvatarView avatar;
        private AgentSession session;
        private Dialog dialog;
        private LinearLayout choices;
        private View actionsRow;
        private Button previous, continueChoice;
        private AgentQuestion renderedQuestion;
        private final java.util.LinkedHashSet<String> selectedChoices =
                new java.util.LinkedHashSet<>();
        private WindowManager.LayoutParams beforeKeyboard;
        private EditText input;
        private LinearLayout transcript;
        private TextView status;
        private ScrollView scroll;
        private ImageButton send, stop;
        private Button undo, result;
        private SharedPreferences preferences;

        @Override
        public void onActivityCreated(Bundle state) {
            super.onActivityCreated(state);
            Activity activity = getActivity();
            style = new AgentPanelStyle(activity);
            session = AgentSession.get(activity);
            preferences = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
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
            preferences.registerOnSharedPreferenceChangeListener(this);
            applyAssistantVisibility();
            session.observe(this);
            onAgentChanged();
        }

        private void applyAssistantVisibility() {
            boolean visible = preferences.getBoolean(ASSISTANT_VISIBLE, true);
            if (avatar != null) {
                avatar.setVisibility(visible ? View.VISIBLE : View.GONE);
            }
            if (!visible && dialog != null) {
                dialog.dismiss();
            }
        }

        @Override
        public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
            if (ASSISTANT_VISIBLE.equals(key) && getActivity() != null) {
                applyAssistantVisibility();
                getActivity().invalidateOptionsMenu();
            }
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
            applyAssistantVisibility();
            protectEditor();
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
            outer.setBackground(style.paperSurface(0xfffffcf4, 16));
            outer.setClipToOutline(true);
            ImageView paper = new ImageView(activity);
            paper.setImageResource(R.drawable.bg_ai_chat_panel);
            paper.setScaleType(ImageView.ScaleType.CENTER_CROP);
            paper.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            FrameLayout.LayoutParams paperLayout = new FrameLayout.LayoutParams(-1, -1);
            paperLayout.setMargins(dp(1), dp(1), dp(1), dp(1));
            outer.addView(paper, paperLayout);
            LinearLayout content = style.column();
            content.setPadding(dp(12), dp(10), dp(12), dp(20));
            outer.addView(content, new FrameLayout.LayoutParams(-1, -1));
            LinearLayout header = new LinearLayout(activity);
            header.setGravity(Gravity.CENTER_VERTICAL);
            ImageButton minimize =
                    style.iconButton(R.drawable.ic_ai_back, R.string.agent_minimize, 0xfffff5dd);
            header.addView(minimize, new LinearLayout.LayoutParams(dp(44), dp(44)));
            minimize.setOnClickListener(view -> dialog.dismiss());
            TextView title = new TextView(activity);
            title.setId(R.id.agent_panel_title);
            title.setText(R.string.agent_title);
            title.setTextSize(18);
            title.setTextColor(INK);
            title.setPaddingRelative(dp(10), 0, 0, 0);
            title.setGravity(Gravity.CENTER_VERTICAL);
            title.setContentDescription(getString(R.string.agent_drag));
            header.addView(title, new LinearLayout.LayoutParams(0, dp(46), 1));
            content.addView(header);
            LinearLayout toolsRow = new LinearLayout(activity);
            Button history = style.button(R.string.agent_history);
            history.setId(R.id.agent_history);
            history.setEnabled(false);
            android.graphics.drawable.Drawable historyIcon = activity.getDrawable(R.drawable.ic_ai_history);
            historyIcon.setBounds(0, 0, dp(22), dp(22));
            history.setCompoundDrawablesRelative(historyIcon, null, null, null);
            history.setCompoundDrawablePadding(dp(8));
            history.setPadding(dp(14), dp(4), dp(14), dp(4));
            previous = style.button(R.string.agent_previous);
            previous.setId(R.id.agent_previous);
            for (Button item : new Button[] {history, previous}) {
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(40), 1);
                params.setMargins(dp(2), dp(8), dp(2), dp(4));
                toolsRow.addView(item, params);
            }
            content.addView(toolsRow);
            previous.setOnClickListener(view -> session.back());
            scroll = new ScrollView(activity);
            transcript = style.column();
            transcript.setId(R.id.agent_transcript);
            LinearLayout chat = style.column();
            chat.addView(transcript);
            choices = style.column();
            choices.setId(R.id.agent_choices);
            chat.addView(choices);
            scroll.addView(chat);
            content.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            status = new TextView(activity);
            status.setTextSize(11);
            status.setTextColor(MUTED_INK);
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            content.addView(status);
            LinearLayout actions = new LinearLayout(activity);
            undo = style.button(R.string.agent_undo);
            undo.setContentDescription(getString(R.string.ai_undo));
            result = style.button(R.string.agent_result);
            for (Button item : new Button[] {undo, result}) {
                actions.addView(item, new LinearLayout.LayoutParams(0, dp(36), 1));
            }
            content.addView(actions);
            actionsRow = actions;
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
            composer.setGravity(Gravity.CENTER_VERTICAL);
            input = new EditText(activity);
            input.setId(R.id.agent_input);
            input.setHint(R.string.agent_input_hint);
            input.setTextSize(14);
            input.setTextColor(INK);
            input.setHintTextColor(MUTED_INK);
            input.setBackground(style.paperSurface(0xfffffaf0, 10));
            input.setPadding(dp(10), dp(8), dp(10), dp(8));
            input.setMaxLines(3);
            input.setInputType(
                    android.text.InputType.TYPE_CLASS_TEXT
                            | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            LinearLayout.LayoutParams inputLayout = new LinearLayout.LayoutParams(0, dp(52), 1);
            inputLayout.setMarginEnd(dp(8));
            composer.addView(input, inputLayout);
            send = style.iconButton(R.drawable.ic_ai_send, R.string.agent_send, INK);
            send.setId(R.id.agent_send);
            composer.addView(send, new LinearLayout.LayoutParams(dp(48), dp(48)));
            stop = style.iconButton(R.drawable.ic_ai_stop, R.string.agent_stop, INK);
            stop.setId(R.id.agent_stop);
            LinearLayout.LayoutParams stopLayout = new LinearLayout.LayoutParams(dp(48), dp(48));
            stopLayout.setMarginStart(dp(4));
            composer.addView(stop, stopLayout);
            content.addView(composer);
            send.setOnClickListener(view -> send());
            stop.setOnClickListener(view -> session.stop());
            TextView resize = new TextView(activity);
            resize.setId(R.id.agent_resize);
            resize.setText("◢");
            resize.setTextSize(16);
            resize.setTextColor(MUTED_INK);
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
            layout.height = preferences.getInt("panel_h", dp(400));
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
            renderedQuestion = null;
            onAgentChanged();
            if (AiSettings.enabled(activity) && session.models == null && !session.running) {
                session.refreshModels();
            }
        }

        private void send() {
            if (input == null || session.running || session.modelsLoading) return;
            String command = input.getText().toString();
            AgentQuestion question = session.question();
            if (question != null) {
                submitChoice(question, new java.util.LinkedHashSet<>(selectedChoices), command);
                return;
            }
            String noteContext = "";
            if (getActivity() instanceof EditorHost) {
                EditorHost editor = (EditorHost) getActivity();
                if (!editor.prepareAgent()) return;
                protectEditor();
                try {
                    noteContext = new org.json.JSONObject().put("id", editor.agentNoteId())
                            .put("title", editor.agentNoteTitle()).toString();
                } catch (org.json.JSONException impossible) { return; }
            }
            if (session.send(command, noteContext)) input.setText("");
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

        @Override
        public void onAgentChanged() {
            if (avatar != null) {
                avatar.setBusy(session.running);
            }
            if (dialog == null || !dialog.isShowing()) {
                return;
            }
            previous.setEnabled(session.canBack());
            renderQuestion();
            transcript.removeAllViews();
            for (AgentSession.Line line : session.lines()) {
                if (line.kind.equals("tool")) continue;
                if (line.mapPreview != null) {
                    addMapPreview(line);
                    continue;
                }
                boolean user = line.kind.equals("user");
                TextView bubble = new TextView(getActivity());
                bubble.setText(user ? line.text : line.text.replace("**", ""));
                bubble.setTextSize(14);
                bubble.setTextIsSelectable(true);
                bubble.setTextColor(user ? INK : 0xfffff5dd);
                bubble.setPadding(dp(12), dp(10), dp(12), dp(10));
                bubble.setBackground(style.paperSurface(user ? 0xffffffff : INK, 12));
                LinearLayout.LayoutParams bubbleLayout = new LinearLayout.LayoutParams(-2, -2);
                bubbleLayout.gravity = user ? Gravity.END : Gravity.START;
                bubbleLayout.setMargins(user ? dp(24) : 0, dp(6), user ? 0 : dp(24), dp(6));
                transcript.addView(bubble, bubbleLayout);
            }
            status.setText(R.string.agent_processing);
            status.setVisibility(session.running ? View.VISIBLE : View.GONE);
            send.setEnabled(!session.running && !session.modelsLoading);
            send.setVisibility(session.running ? View.GONE : View.VISIBLE);
            send.setAlpha(send.isEnabled() ? 1f : 0.5f);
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
            scroll.post(
                    () -> {
                        if (scroll != null) {
                            if (session.proposal() != null) scroll.scrollTo(0, choices.getTop());
                            else scroll.fullScroll(View.FOCUS_DOWN);
                        }
                    });
        }

        private void addMapPreview(AgentSession.Line line) {
            AgentMapPreviewCard card = new AgentMapPreviewCard(getActivity(), session, line,
                    Math.max(dp(120), Math.min(dp(240), scroll.getHeight() - dp(100))));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.setMargins(0, dp(6), 0, dp(6));
            transcript.addView(card, params);
        }

        private void renderQuestion() {
            AgentQuestion question = session.question();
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
            if (question.callId.startsWith("confirm_")) {
                TextView heading = new TextView(getActivity());
                heading.setText(question.text);
                heading.setTextColor(INK);
                heading.setTextSize(14);
                choices.addView(heading);
                LinearLayout buttons = new LinearLayout(getActivity());
                for (AgentQuestion.Option option : question.options) {
                    Button action = style.button(R.string.agent_continue);
                    action.setText(option.label);
                    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(44), 1);
                    params.setMargins(dp(2), dp(6), dp(2), dp(6));
                    buttons.addView(action, params);
                    action.setOnClickListener(view -> session.answer(question.callId,
                            new java.util.LinkedHashSet<>(java.util.Collections.singleton(option.id)), ""));
                }
                choices.addView(buttons);
                return;
            }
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
                for (AgentQuestion.Option option : question.options) {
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
            for (AgentQuestion.Option option : question.options) {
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
            continueChoice = style.button(R.string.agent_continue);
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
                AgentQuestion question, java.util.Set<String> selected, String extra) {
            if (session.answer(question.callId, selected, extra)) input.setText("");
        }

        @Override
        public void onPause() {
            if (getActivity() != null && getActivity().isFinishing() && session != null) {
                session.unprotect(this);
            }
            if (dialog != null) {
                dialog.dismiss();
            }
            super.onPause();
        }

        @Override
        public void onDestroy() {
            if (preferences != null) {
                preferences.unregisterOnSharedPreferenceChangeListener(this);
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
            style = null;
            super.onDestroy();
        }
    }
}
