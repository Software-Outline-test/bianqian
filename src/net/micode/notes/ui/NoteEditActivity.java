/*
 * Copyright (c) 2010-2011, The MiCode Open Source Community (www.micode.net)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package net.micode.notes.ui;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.SearchManager;
import android.appwidget.AppWidgetManager;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Icon;
import android.graphics.Paint;
import android.os.Build;
import android.os.Bundle;
import android.preference.PreferenceManager;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.text.style.BackgroundColorSpan;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.View.OnClickListener;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.CompoundButton.OnCheckedChangeListener;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import net.micode.notes.R;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.TextNote;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.model.NoteTags;
import net.micode.notes.model.NoteTemplate;
import net.micode.notes.model.NoteEditSession;
import net.micode.notes.model.NoteAttachments;
import net.micode.notes.ai.AiDraft;
import net.micode.notes.ai.AiEditState;
import net.micode.notes.ai.AiResultApplier;
import net.micode.notes.ai.AiSessionStore;
import net.micode.notes.tool.NoteWordCount;
import net.micode.notes.tool.SafeLog;
import net.micode.notes.model.WorkingNote.NoteSettingChangedListener;
import net.micode.notes.tool.DataUtils;
import net.micode.notes.tool.ResourceParser;
import net.micode.notes.tool.ResourceParser.TextAppearanceResources;
import net.micode.notes.ui.DateTimePickerDialog.OnDateTimeSetListener;
import net.micode.notes.ui.NoteEditText.OnTextViewChangeListener;
import net.micode.notes.widget.NoteWidgetProvider_2x;
import net.micode.notes.widget.NoteWidgetProvider_4x;

import java.util.HashMap;
import java.util.Collections;
import java.util.Map;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


public class NoteEditActivity extends Activity implements OnClickListener,
        NoteSettingChangedListener, OnTextViewChangeListener, AgentUi.EditorHost {
    private class HeadViewHolder {
        public TextView tvModified;

        public ImageView ivAlertIcon;

        public TextView tvAlertDate;

        public ImageView ibSetBgColor;
    }

    private static final Map<Integer, Integer> sBgSelectorBtnsMap = new HashMap<Integer, Integer>();
    static {
        sBgSelectorBtnsMap.put(R.id.iv_bg_yellow, ResourceParser.YELLOW);
        sBgSelectorBtnsMap.put(R.id.iv_bg_red, ResourceParser.RED);
        sBgSelectorBtnsMap.put(R.id.iv_bg_blue, ResourceParser.BLUE);
        sBgSelectorBtnsMap.put(R.id.iv_bg_green, ResourceParser.GREEN);
        sBgSelectorBtnsMap.put(R.id.iv_bg_white, ResourceParser.WHITE);
    }

    private static final Map<Integer, Integer> sBgSelectorSelectionMap = new HashMap<Integer, Integer>();
    static {
        sBgSelectorSelectionMap.put(ResourceParser.YELLOW, R.id.iv_bg_yellow_select);
        sBgSelectorSelectionMap.put(ResourceParser.RED, R.id.iv_bg_red_select);
        sBgSelectorSelectionMap.put(ResourceParser.BLUE, R.id.iv_bg_blue_select);
        sBgSelectorSelectionMap.put(ResourceParser.GREEN, R.id.iv_bg_green_select);
        sBgSelectorSelectionMap.put(ResourceParser.WHITE, R.id.iv_bg_white_select);
    }

    private static final Map<Integer, Integer> sFontSizeBtnsMap = new HashMap<Integer, Integer>();
    static {
        sFontSizeBtnsMap.put(R.id.ll_font_large, ResourceParser.TEXT_LARGE);
        sFontSizeBtnsMap.put(R.id.ll_font_small, ResourceParser.TEXT_SMALL);
        sFontSizeBtnsMap.put(R.id.ll_font_normal, ResourceParser.TEXT_MEDIUM);
        sFontSizeBtnsMap.put(R.id.ll_font_super, ResourceParser.TEXT_SUPER);
    }

    private static final Map<Integer, Integer> sFontSelectorSelectionMap = new HashMap<Integer, Integer>();
    static {
        sFontSelectorSelectionMap.put(ResourceParser.TEXT_LARGE, R.id.iv_large_select);
        sFontSelectorSelectionMap.put(ResourceParser.TEXT_SMALL, R.id.iv_small_select);
        sFontSelectorSelectionMap.put(ResourceParser.TEXT_MEDIUM, R.id.iv_medium_select);
        sFontSelectorSelectionMap.put(ResourceParser.TEXT_SUPER, R.id.iv_super_select);
    }

    private static final String TAG = "NoteEditActivity";

    private HeadViewHolder mNoteHeaderHolder;

    private View mHeadViewPanel;

    private View mNoteBgColorSelector;

    private View mFontSizeSelector;

    private EditText mNoteEditor;
    private EditText mTitleEditor;

    private View mNoteEditorPanel;

    private WorkingNote mWorkingNote;
    private NoteEditSession mEditSession;
    private boolean mDiscardedOnExit;
    private static final String STATE_EDIT_SESSION = "note_edit_checkpoint";

    private SharedPreferences mSharedPrefs;
    private int mFontSizeId;

    private static final String PREFERENCE_FONT_SIZE = "pref_font_size";

    private static final int SHORTCUT_ICON_TITLE_MAX_LEN = 10;

    public static final String TAG_CHECKED = String.valueOf('\u221A');
    public static final String TAG_UNCHECKED = String.valueOf('\u25A1');

    private LinearLayout mEditTextList;

    private String mUserQuery;
    private Pattern mPattern;

    private static final String STATE_DRAFT = "note_draft";
    private static final String STATE_TAGS = "note_tags";
    private static final String STATE_MODE = "note_mode";
    private static final String STATE_NEW_NOTE_PROMPT = "new_note_tag_prompt";
    private TextView mTagsView;
    private AlertDialog mFeatureDialog;
    private android.app.Dialog mMindMapDialog;
    private MindMapEditor mInlineMindMap;
    private boolean mAgentResumed;
    private boolean mNewNoteTagPromptOpen;

    /** Retain blank task slots and distinguish checklist tasks from ordinary section text. */
    private static final class ChecklistRow {
        final boolean checkable;
        final boolean keepEmpty;

        ChecklistRow(boolean checkable, boolean keepEmpty) {
            this.checkable = checkable;
            this.keepEmpty = keepEmpty;
        }
    }

    private static final int REQUEST_ATTACHMENT = 740;
    private static final int REQUEST_AI = 741;
    private AiEditState mAiState;
    private AttachmentImportFragment mAttachmentImport;
    private final TextWatcher mCountWatcher = new TextWatcher() {
        public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
        public void onTextChanged(CharSequence s, int start, int before, int count) { scheduleWordCount(); }
        public void afterTextChanged(Editable s) { }
    };
    private void scheduleWordCount() {
        View count = findViewById(R.id.note_word_count);
        if (count != null) { count.removeCallbacks(mUpdateWordCount); count.post(mUpdateWordCount); }
    }
    private final Runnable mUpdateWordCount = () -> {
        if (mTitleEditor == null || mNoteEditor == null || mWorkingNote == null) { return; }
        int count = NoteWordCount.count(mTitleEditor.getText());
        if (mWorkingNote.getCheckListMode() == TextNote.MODE_CHECK_LIST) {
            for (int i = 0; i < mEditTextList.getChildCount(); i++) {
                EditText row = (EditText) mEditTextList.getChildAt(i).findViewById(R.id.et_edit_text);
                count += NoteWordCount.count(row.getText());
            }
        } else { count += NoteWordCount.count(mNoteEditor.getText()); }
        TextView label = (TextView) findViewById(R.id.note_word_count);
        int attachments = NoteAttachments.decode(mWorkingNote.getAttachments()).size();
        String attachmentLabel = attachments == 0 ? ""
                : getString(R.string.note_attachment_count, attachments) + "    ";
        label.setText(attachmentLabel + getString(R.string.note_word_count, count));
        label.setContentDescription(attachmentLabel + getString(R.string.note_word_count_description, count));
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        this.setContentView(R.layout.note_edit);
        AgentUi.install(this);
        DropdownMenu.bindOptionsButton(this);

        Intent initialIntent = getIntent();
        if (savedInstanceState != null && savedInstanceState.getLong(Intent.EXTRA_UID) > 0) {
            initialIntent = new Intent(Intent.ACTION_VIEW);
            initialIntent.putExtra(Intent.EXTRA_UID, savedInstanceState.getLong(Intent.EXTRA_UID));
        }
        if (!initActivityState(initialIntent)) {
            finish();
            return;
        }
        if (savedInstanceState != null && savedInstanceState.containsKey(STATE_DRAFT)) {
            // Restore even an empty, unsaved draft without opening note ID zero.
            mWorkingNote.setOnSettingStatusChangedListener(null);
            mWorkingNote.setWorkingText(savedInstanceState.getString(STATE_DRAFT));
            mWorkingNote.setTitle(savedInstanceState.getString("draft_title", mWorkingNote.getTitle()));
            mWorkingNote.setAttachments(savedInstanceState.getString("draft_attachments", mWorkingNote.getAttachments()));
            mWorkingNote.setMindMap(savedInstanceState.getString("draft_mind_map", mWorkingNote.getMindMap()));
            mWorkingNote.setTags(savedInstanceState.getInt(STATE_TAGS));
            mWorkingNote.setCheckListMode(savedInstanceState.getInt(STATE_MODE));
            mWorkingNote.setBgColorId(savedInstanceState.getInt("draft_background"));
            mWorkingNote.setWidgetId(savedInstanceState.getInt("draft_widget_id"));
            mWorkingNote.setWidgetType(savedInstanceState.getInt("draft_widget_type"));
            mWorkingNote.setAlertDate(savedInstanceState.getLong("draft_alert"), false);
            mWorkingNote.setOnSettingStatusChangedListener(this);
        }
        if (savedInstanceState != null && savedInstanceState.containsKey(STATE_EDIT_SESSION)) {
            mEditSession = NoteEditSession.fromBundle(savedInstanceState.getBundle(STATE_EDIT_SESSION));
        }
        mAiState = (AiEditState) getFragmentManager().findFragmentByTag("ai_edit_state");
        if (mAiState == null) {
            mAiState = new AiEditState();
            getFragmentManager().beginTransaction().add(mAiState, "ai_edit_state").commit();
            getFragmentManager().executePendingTransactions();
        }
        mAttachmentImport = (AttachmentImportFragment) getFragmentManager().findFragmentByTag("attachments");
        if (mAttachmentImport == null) {
            mAttachmentImport = new AttachmentImportFragment();
            getFragmentManager().beginTransaction().add(mAttachmentImport, "attachments").commit();
            getFragmentManager().executePendingTransactions();
        }
        initResources();
        mTitleEditor.addTextChangedListener(mCountWatcher);
        mNoteEditor.addTextChangedListener(mCountWatcher);
        scheduleWordCount();
        mNewNoteTagPromptOpen = savedInstanceState != null
                && savedInstanceState.getBoolean(STATE_NEW_NOTE_PROMPT);
        if (mNewNoteTagPromptOpen || (savedInstanceState == null
                && Intent.ACTION_INSERT_OR_EDIT.equals(getIntent().getAction())
                && mWorkingNote.isBlankNewNote())) {
            findViewById(R.id.note_tags).post(this::showNewNoteTagPrompt);
        }
    }

    /**
     * Current activity may be killed when the memory is low. Once it is killed, for another time
     * user load this activity, we should restore the former state
     */
    @Override
    protected void onRestoreInstanceState(Bundle savedInstanceState) {
        super.onRestoreInstanceState(savedInstanceState);
        // The model is restored in onCreate, before view initialization.
    }

    private boolean initActivityState(Intent intent) {
        /**
         * If the user specified the {@link Intent#ACTION_VIEW} but not provided with id,
         * then jump to the NotesListActivity
         */
        mWorkingNote = null;
        if (TextUtils.equals(Intent.ACTION_VIEW, intent.getAction())) {
            long noteId = intent.getLongExtra(Intent.EXTRA_UID, 0);
            mUserQuery = "";

            /**
             * Starting from the searched result
             */
            if (intent.hasExtra(SearchManager.EXTRA_DATA_KEY)) {
                noteId = Long.parseLong(intent.getStringExtra(SearchManager.EXTRA_DATA_KEY));
                mUserQuery = intent.getStringExtra(SearchManager.USER_QUERY);
            }

            if (!DataUtils.visibleInNoteDatabase(getContentResolver(), noteId, Notes.TYPE_NOTE)) {
                Intent jump = new Intent(this, NotesListActivity.class);
                startActivity(jump);
                showToast(R.string.error_note_not_exist);
                finish();
                return false;
            } else {
                mWorkingNote = WorkingNote.load(this, noteId);
                if (mWorkingNote == null) {
                    Log.e(TAG, "load note failed with note id" + noteId);
                    finish();
                    return false;
                }
            }
            getWindow().setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        } else if(TextUtils.equals(Intent.ACTION_INSERT_OR_EDIT, intent.getAction())) {
            // New note
            long folderId = intent.getLongExtra(Notes.INTENT_EXTRA_FOLDER_ID, 0);
            int widgetId = intent.getIntExtra(Notes.INTENT_EXTRA_WIDGET_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID);
            int widgetType = intent.getIntExtra(Notes.INTENT_EXTRA_WIDGET_TYPE,
                    Notes.TYPE_WIDGET_INVALIDE);
            int bgResId = intent.getIntExtra(Notes.INTENT_EXTRA_BACKGROUND_ID,
                    ResourceParser.getDefaultBgId(this));

            // Parse call-record note
            String phoneNumber = intent.getStringExtra(Intent.EXTRA_PHONE_NUMBER);
            long callDate = intent.getLongExtra(Notes.INTENT_EXTRA_CALL_DATE, 0);
            if (callDate != 0 && phoneNumber != null) {
                if (TextUtils.isEmpty(phoneNumber)) {
                    Log.w(TAG, "The call record number is null");
                }
                long noteId = 0;
                if ((noteId = DataUtils.getNoteIdByPhoneNumberAndCallDate(getContentResolver(),
                        phoneNumber, callDate)) > 0) {
                    mWorkingNote = WorkingNote.load(this, noteId);
                    if (mWorkingNote == null) {
                        Log.e(TAG, "load call note failed with note id" + noteId);
                        finish();
                        return false;
                    }
                } else {
                    mWorkingNote = WorkingNote.createEmptyNote(this, folderId, widgetId,
                            widgetType, bgResId);
                    mWorkingNote.convertToCallNote(phoneNumber, callDate);
                }
            } else {
                mWorkingNote = WorkingNote.createEmptyNote(this, folderId, widgetId, widgetType,
                        bgResId);
            }

            getWindow().setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                            | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        } else {
            Log.e(TAG, "Intent not specified action, should not support");
            finish();
            return false;
        }
        if (!mWorkingNote.existInDatabase()) {
            mWorkingNote.setTags(intent.getIntExtra(Notes.INTENT_EXTRA_TAGS, 0) & NoteTags.ALL);
        }
        try {
            mEditSession = mWorkingNote.beginEditSession();
        } catch (RuntimeException error) {
            SafeLog.error(TAG, "Read note checkpoint failed", error);
            showToast(R.string.note_checkpoint_failed);
            return false;
        }
        if (!mWorkingNote.existInDatabase() && Intent.ACTION_INSERT_OR_EDIT.equals(intent.getAction())
                && intent.hasExtra(Notes.INTENT_EXTRA_OCR_TEXT)) {
            String imported = intent.getStringExtra(Notes.INTENT_EXTRA_OCR_TEXT);
            String title = intent.getStringExtra(Notes.INTENT_EXTRA_OCR_TITLE);
            if (imported == null || imported.trim().length() == 0
                    || imported.length() > net.micode.notes.ocr.OcrDraft.MAX_TEXT_LENGTH
                    || (title != null && title.length() > net.micode.notes.ocr.OcrDraft.MAX_TITLE_LENGTH)) {
                showToast(R.string.ocr_text_too_long);
                return false;
            }
            // Capture the empty-note checkpoint first: discarding an imported draft creates no note.
            mWorkingNote.setWorkingText(imported);
            mWorkingNote.setTitle(title == null ? "" : title);
        }
        mDiscardedOnExit = false;
        if (!mWorkingNote.existInDatabase() && intent.hasExtra(AiSessionStore.EXTRA_DRAFT)) {
            String token = intent.getStringExtra(AiSessionStore.EXTRA_DRAFT);
            AiSessionStore.Session draft = AiSessionStore.get(token);
            if (draft == null) { showToast(R.string.ai_expired); return false; }
            // The empty checkpoint was captured above, so direct exit discards the AI draft.
            mWorkingNote.setTitle(draft.title);
            mWorkingNote.setWorkingText(draft.body);
            mWorkingNote.setCheckListMode(draft.checklist ? TextNote.MODE_CHECK_LIST : 0);
            AiSessionStore.remove(token);
        }
        mWorkingNote.setOnSettingStatusChangedListener(this);
        return true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        mAgentResumed = true;
        if (!isFinishing() && mNoteEditor != null) {
            initNoteScreen();
            consumeAttachmentResult();
        }
    }

    private void initNoteScreen() {
        mTitleEditor.setText(getHighlightQueryResult(mWorkingNote.getTitle(), mUserQuery));
        mNoteEditor.setTextAppearance(this, TextAppearanceResources
                .getTexAppearanceResource(mFontSizeId));
        if (mWorkingNote.getCheckListMode() == TextNote.MODE_CHECK_LIST) {
            switchToListMode(mWorkingNote.getContent());
        } else {
            mNoteEditor.setText(getHighlightQueryResult(mWorkingNote.getContent(), mUserQuery));
            mNoteEditor.setSelection(mNoteEditor.getText().length());
        }
        for (Integer id : sBgSelectorSelectionMap.keySet()) {
            findViewById(sBgSelectorSelectionMap.get(id)).setVisibility(View.GONE);
        }
        mHeadViewPanel.setBackgroundResource(mWorkingNote.getTitleBgResId());
        mNoteEditorPanel.setBackgroundResource(mWorkingNote.getBgColorResId());

        mNoteHeaderHolder.tvModified.setText(DateUtils.formatDateTime(this,
                mWorkingNote.getModifiedDate(), DateUtils.FORMAT_SHOW_DATE
                        | DateUtils.FORMAT_NUMERIC_DATE | DateUtils.FORMAT_SHOW_TIME
                        | DateUtils.FORMAT_SHOW_YEAR));

        /**
         * TODO: Add the menu for setting alert. Currently disable it because the DateTimePicker
         * is not ready
         */
        showAlertHeader();
        updateTitleTextSize();
        updateTagsView();
        scheduleWordCount();
        refreshMindMap();
    }

    private void refreshMindMap() {
        View section=findViewById(R.id.mind_map_section);
        boolean available=!mWorkingNote.getMindMap().isEmpty();section.setVisibility(available?View.VISIBLE:View.GONE);
        mNoteEditor.setEnabled(true);
        if(available){
            try{
                net.micode.notes.model.MindMap map=net.micode.notes.model.MindMap.parse(mWorkingNote.getMindMap());
                if (mInlineMindMap != null && mInlineMindMap.matches(map.json())) return;
                if (mInlineMindMap != null) mInlineMindMap.close();
                android.widget.LinearLayout container=(android.widget.LinearLayout)section;
                container.removeAllViews();
                MindMapView canvas = new MindMapView(this);
                canvas.setId(R.id.note_mind_map);
                container.addView(canvas, new android.widget.LinearLayout.LayoutParams(-1, (int)(280*getResources().getDisplayMetrics().density)));
                mInlineMindMap=MindMapEditor.attach(this,map,container,canvas,updated->{
                    mWorkingNote.setMindMap(updated.json());
                });
            }catch(IllegalArgumentException failure){section.setVisibility(View.GONE);mNoteEditor.setEnabled(true);}
        } else if (mInlineMindMap != null) {
            mInlineMindMap.close(); mInlineMindMap = null;
        }
    }

    private void showAlertHeader() {
        if (mWorkingNote.hasClockAlert()) {
            long time = System.currentTimeMillis();
            if (time > mWorkingNote.getAlertDate()) {
                mNoteHeaderHolder.tvAlertDate.setText(R.string.note_alert_expired);
            } else {
                mNoteHeaderHolder.tvAlertDate.setText(DateUtils.getRelativeTimeSpanString(
                        mWorkingNote.getAlertDate(), time, DateUtils.MINUTE_IN_MILLIS));
            }
            mNoteHeaderHolder.tvAlertDate.setVisibility(View.VISIBLE);
            mNoteHeaderHolder.ivAlertIcon.setVisibility(View.VISIBLE);
        } else {
            mNoteHeaderHolder.tvAlertDate.setVisibility(View.GONE);
            mNoteHeaderHolder.ivAlertIcon.setVisibility(View.GONE);
        };
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (mAiState != null) { mAiState.reset(); }
        if (mAttachmentImport != null) { mAttachmentImport.invalidate(); }
        if (mFeatureDialog != null) {
            mFeatureDialog.dismiss();
        }
        mNewNoteTagPromptOpen = false;
        setIntent(intent);
        if (initActivityState(intent)) {
            initNoteScreen();
            if (Intent.ACTION_INSERT_OR_EDIT.equals(intent.getAction())
                    && mWorkingNote.isBlankNewNote()) {
                showNewNoteTagPrompt();
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (mWorkingNote == null || mNoteEditor == null || mEditSession == null) {
            return;
        }
        /**
         * For new note without note id, we should firstly save it to
         * generate a id. If the editing note is not worth saving, there
         * is no id which is equivalent to create new note
         */
        if (!mDiscardedOnExit && !mWorkingNote.existInDatabase()) {
            saveNote();
        }
        getWorkingText();
        outState.putLong(Intent.EXTRA_UID, mWorkingNote.getNoteId());
        outState.putString(STATE_DRAFT, mWorkingNote.getContent());
        outState.putString("draft_title", mWorkingNote.getTitle());
        outState.putString("draft_attachments", mWorkingNote.getAttachments());
        outState.putString("draft_mind_map", mWorkingNote.getMindMap());
        outState.putInt(STATE_TAGS, mWorkingNote.getTags());
        outState.putInt(STATE_MODE, mWorkingNote.getCheckListMode());
        outState.putInt("draft_background", mWorkingNote.getBgColorId());
        outState.putInt("draft_widget_id", mWorkingNote.getWidgetId());
        outState.putInt("draft_widget_type", mWorkingNote.getWidgetType());
        outState.putLong("draft_alert", mWorkingNote.getAlertDate());
        outState.putBoolean(STATE_NEW_NOTE_PROMPT, mNewNoteTagPromptOpen);
        outState.putBundle(STATE_EDIT_SESSION, mEditSession.toBundle());
        Log.d(TAG, "Save working note id: " + mWorkingNote.getNoteId() + " onSaveInstanceState");
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (mNoteBgColorSelector.getVisibility() == View.VISIBLE
                && !inRangeOfView(mNoteBgColorSelector, ev)) {
            mNoteBgColorSelector.setVisibility(View.GONE);
            return true;
        }

        if (mFontSizeSelector.getVisibility() == View.VISIBLE
                && !inRangeOfView(mFontSizeSelector, ev)) {
            mFontSizeSelector.setVisibility(View.GONE);
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    private boolean inRangeOfView(View view, MotionEvent ev) {
        int []location = new int[2];
        view.getLocationOnScreen(location);
        int x = location[0];
        int y = location[1];
        if (ev.getX() < x
                || ev.getX() > (x + view.getWidth())
                || ev.getY() < y
                || ev.getY() > (y + view.getHeight())) {
                    return false;
                }
        return true;
    }

    private void initResources() {
        mHeadViewPanel = findViewById(R.id.note_title);
        mNoteHeaderHolder = new HeadViewHolder();
        mNoteHeaderHolder.tvModified = (TextView) findViewById(R.id.tv_modified_date);
        mNoteHeaderHolder.ivAlertIcon = (ImageView) findViewById(R.id.iv_alert_icon);
        mNoteHeaderHolder.tvAlertDate = (TextView) findViewById(R.id.tv_alert_date);
        mNoteHeaderHolder.ibSetBgColor = (ImageView) findViewById(R.id.btn_set_bg_color);
        mNoteHeaderHolder.ibSetBgColor.setOnClickListener(this);
        mNoteEditor = (EditText) findViewById(R.id.note_edit_view);
        mTagsView = (TextView) findViewById(R.id.note_tags);
        mTitleEditor = (EditText) findViewById(R.id.note_title_input);
        findViewById(R.id.btn_save_note).setOnClickListener(this);
        findViewById(R.id.btn_exit_note).setOnClickListener(this);
        mNoteEditorPanel = findViewById(R.id.sv_note_edit);
        mNoteBgColorSelector = findViewById(R.id.note_bg_color_selector);
        for (int id : sBgSelectorBtnsMap.keySet()) {
            ImageView iv = (ImageView) findViewById(id);
            iv.setOnClickListener(this);
        }

        mFontSizeSelector = findViewById(R.id.font_size_selector);
        for (int id : sFontSizeBtnsMap.keySet()) {
            View view = findViewById(id);
            view.setOnClickListener(this);
        };
        mSharedPrefs = PreferenceManager.getDefaultSharedPreferences(this);
        mFontSizeId = mSharedPrefs.getInt(PREFERENCE_FONT_SIZE, ResourceParser.BG_DEFAULT_FONT_SIZE);
        /**
         * HACKME: Fix bug of store the resource id in shared preference.
         * The id may larger than the length of resources, in this case,
         * return the {@link ResourceParser#BG_DEFAULT_FONT_SIZE}
         */
        if(mFontSizeId >= TextAppearanceResources.getResourcesSize()) {
            mFontSizeId = ResourceParser.BG_DEFAULT_FONT_SIZE;
        }
        mEditTextList = (LinearLayout) findViewById(R.id.note_edit_list);
    }

    @Override
    protected void onPause() {
        mAgentResumed = false;
        super.onPause();
        if (mNoteEditor == null) {
            return;
        }
        if (!mDiscardedOnExit && mWorkingNote != null && mNoteEditor != null && saveNote()) {
            Log.d(TAG, "Note data was saved with length:" + mWorkingNote.getContent().length());
        }
        clearSettingState();
    }

    private void updateWidget() {
        updateWidget(mWorkingNote.getWidgetId(), mWorkingNote.getWidgetType());
    }

    private void updateWidget(int widgetId, int widgetType) {
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            return;
        }
        Intent intent = new Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE);
        if (widgetType == Notes.TYPE_WIDGET_2X) {
            intent.setClass(this, NoteWidgetProvider_2x.class);
        } else if (widgetType == Notes.TYPE_WIDGET_4X) {
            intent.setClass(this, NoteWidgetProvider_4x.class);
        } else {
            Log.e(TAG, "Unspported widget type");
            return;
        }

        intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, new int[] {
            widgetId
        });

        sendBroadcast(intent);
        setResult(RESULT_OK, intent);
    }

    public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.btn_save_note) {
            saveCheckpointOrShowError();
        } else if (id == R.id.btn_exit_note) {
            requestExit();
        } else if (id == R.id.btn_set_bg_color) {
            mNoteBgColorSelector.setVisibility(View.VISIBLE);
            findViewById(sBgSelectorSelectionMap.get(mWorkingNote.getBgColorId())).setVisibility(
                    View.VISIBLE);
        } else if (sBgSelectorBtnsMap.containsKey(id)) {
            findViewById(sBgSelectorSelectionMap.get(mWorkingNote.getBgColorId())).setVisibility(
                    View.GONE);
            mWorkingNote.setBgColorId(sBgSelectorBtnsMap.get(id));
            mNoteBgColorSelector.setVisibility(View.GONE);
        } else if (sFontSizeBtnsMap.containsKey(id)) {
            findViewById(sFontSelectorSelectionMap.get(mFontSizeId)).setVisibility(View.GONE);
            mFontSizeId = sFontSizeBtnsMap.get(id);
            mSharedPrefs.edit().putInt(PREFERENCE_FONT_SIZE, mFontSizeId).apply();
            findViewById(sFontSelectorSelectionMap.get(mFontSizeId)).setVisibility(View.VISIBLE);
            if (mWorkingNote.getCheckListMode() == TextNote.MODE_CHECK_LIST) {
                getWorkingText();
                switchToListMode(mWorkingNote.getContent());
            } else {
                mNoteEditor.setTextAppearance(this,
                        TextAppearanceResources.getTexAppearanceResource(mFontSizeId));
            }
            updateTitleTextSize();
            mFontSizeSelector.setVisibility(View.GONE);
        }
    }

    @Override
    public void onBackPressed() {
        if(clearSettingState()) {
            return;
        }
        requestExit();
    }

    private void requestExit() {
        if (mAttachmentImport != null && mAttachmentImport.isBusy()) { showToast(R.string.attachment_busy); return; }
        getWorkingText();
        if (!mEditSession.hasChanges(mWorkingNote)) {
            finish();
            return;
        }
        mFeatureDialog = new AlertDialog.Builder(this)
                .setMessage(R.string.note_unsaved_changes)
                .setPositiveButton(R.string.note_save_and_exit, (dialog, which) -> {
                    if (saveCheckpointOrShowError()) {
                        finish();
                    }
                })
                .setNegativeButton(R.string.note_discard_and_exit,
                        (dialog, which) -> discardAndExit())
                .show();
    }

    /** Only an explicit save advances the state restored by "Exit without saving". */
    private boolean saveCheckpointOrShowError() {
        if (mAttachmentImport != null && mAttachmentImport.isBusy()) { showToast(R.string.attachment_busy); return false; }
        if (!saveNoteOrShowError()) {
            return false;
        }
        try {
            mEditSession = mWorkingNote.beginEditSession();
            return true;
        } catch (RuntimeException error) {
            SafeLog.error(TAG, "Read saved note checkpoint failed", error);
            showToast(R.string.note_checkpoint_failed);
            return false;
        }
    }

    private void discardAndExit() {
        if (mAttachmentImport != null && mAttachmentImport.isBusy()) { showToast(R.string.attachment_busy); return; }
        if (!mWorkingNote.discardChanges(mEditSession)) {
            showToast(R.string.note_discard_failed);
            return;
        }
        // finish() invokes onPause: do not write the discarded working copy back.
        mDiscardedOnExit = true;
        try {
            restoreCheckpointReminder();
            updateWidget();
            if (mEditSession.getWidgetId() != mWorkingNote.getWidgetId()
                    || mEditSession.getWidgetType() != mWorkingNote.getWidgetType()) {
                updateWidget(mEditSession.getWidgetId(), mEditSession.getWidgetType());
            }
        } catch (RuntimeException error) {
            SafeLog.error(TAG, "Refresh note after discard failed", error);
            showToast(R.string.note_discard_refresh_failed);
        }
        setResult(RESULT_OK);
        finish();
    }

    private void restoreCheckpointReminder() {
        long noteId = mWorkingNote.getNoteId();
        if (noteId <= 0 || mWorkingNote.getAlertDate() == mEditSession.getAlertDate()) {
            return;
        }
        Intent intent = new Intent(this, AlarmReceiver.class);
        intent.setData(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, noteId));
        PendingIntent pending = PendingIntent.getBroadcast(this, 0, intent, 0);
        AlarmManager alarms = (AlarmManager) getSystemService(ALARM_SERVICE);
        alarms.cancel(pending);
        long restoredDate = mEditSession.getAlertDate();
        if (restoredDate > System.currentTimeMillis()) {
            alarms.set(AlarmManager.RTC_WAKEUP, restoredDate, pending);
        } else {
            pending.cancel();
        }
    }

    private boolean saveNoteOrShowError() {
        if (mInlineMindMap != null) mInlineMindMap.flush();
        getWorkingText();
        if (mWorkingNote.isBlankNewNote()) {
            return true;
        }
        if (!mWorkingNote.hasUnsavedChanges()) {
            return true;
        }
        if (saveNote()) {
            return true;
        }
        Toast.makeText(this, R.string.note_save_failed, Toast.LENGTH_SHORT).show();
        return false;
    }

    private boolean clearSettingState() {
        if (mNoteBgColorSelector.getVisibility() == View.VISIBLE) {
            mNoteBgColorSelector.setVisibility(View.GONE);
            return true;
        } else if (mFontSizeSelector.getVisibility() == View.VISIBLE) {
            mFontSizeSelector.setVisibility(View.GONE);
            return true;
        }
        return false;
    }

    public void onBackgroundColorChanged() {
        findViewById(sBgSelectorSelectionMap.get(mWorkingNote.getBgColorId())).setVisibility(
                View.VISIBLE);
        mNoteEditorPanel.setBackgroundResource(mWorkingNote.getBgColorResId());
        mHeadViewPanel.setBackgroundResource(mWorkingNote.getTitleBgResId());
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        if (isFinishing()) {
            return true;
        }
        clearSettingState();
        menu.clear();
        if (mWorkingNote.getFolderId() == Notes.ID_CALL_RECORD_FOLDER) {
            getMenuInflater().inflate(R.menu.call_note_edit, menu);
        } else {
            getMenuInflater().inflate(R.menu.note_edit, menu);
        }
        if (mWorkingNote.getCheckListMode() == TextNote.MODE_CHECK_LIST) {
            menu.findItem(R.id.menu_list_mode).setTitle(R.string.menu_normal_mode);
        } else {
            menu.findItem(R.id.menu_list_mode).setTitle(R.string.menu_list_mode);
        }
        if (mWorkingNote.hasClockAlert()) {
            menu.findItem(R.id.menu_alert).setVisible(false);
        } else {
            menu.findItem(R.id.menu_delete_remind).setVisible(false);
        }
        if(menu.findItem(R.id.menu_ai_undo)!=null){menu.findItem(R.id.menu_ai_undo).setVisible(mAiState != null && mAiState.undoBefore != null);}
        menu.findItem(R.id.menu_list_mode).setVisible(mWorkingNote.getMindMap().isEmpty());
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == R.id.menu_ai_assistant) { AgentUi.toggle(this); return true; }
        if (item.getItemId() == R.id.menu_ai_agent) { AgentUi.toggle(this); return true; }
        if (item.getItemId() == R.id.menu_ai_undo) { undoAiChange(); return true; }
        if (item.getItemId() == R.id.menu_attachments) { showAttachments(); return true; }
        if (item.getItemId() == R.id.menu_note_tags) {
            showTagChooser(false);
            return true;
        }
        if (item.getItemId() == R.id.menu_use_template) {
            showTemplatesForCurrentTags();
            return true;
        }
        switch (item.getItemId()) {
            case R.id.menu_font_size:
                mFontSizeSelector.setVisibility(View.VISIBLE);
                findViewById(sFontSelectorSelectionMap.get(mFontSizeId)).setVisibility(View.VISIBLE);
                break;
            case R.id.menu_list_mode:
                mWorkingNote.setCheckListMode(mWorkingNote.getCheckListMode() == 0 ?
                        TextNote.MODE_CHECK_LIST : 0);
                break;
            case R.id.menu_share:
                getWorkingText();
                sendTo(this, mWorkingNote.getDisplayContent());
                break;
            case R.id.menu_send_to_desktop:
                sendToDesktop();
                break;
            case R.id.menu_alert:
                setReminder();
                break;
            case R.id.menu_delete_remind:
                mWorkingNote.setAlertDate(0, false);
                break;
            default:
                break;
        }
        return true;
    }

    private void showAttachments() {
        if (mAttachmentImport.isBusy()) { showToast(R.string.attachment_busy); return; }
        java.util.ArrayList<NoteAttachments.Entry> entries =
                NoteAttachments.decode(mWorkingNote.getAttachments());
        String[] names = new String[entries.size() + 1];
        names[0] = getString(R.string.attachment_add);
        for (int i = 0; i < entries.size(); i++) { names[i + 1] = entries.get(i).name; }
        mFeatureDialog = new AlertDialog.Builder(this).setTitle(R.string.menu_attachments)
                .setItems(names, (dialog, which) -> {
                    if (which == 0) {
                        if (entries.size() >= NoteAttachments.MAX_COUNT) {
                            showToast(R.string.attachment_limit); return;
                        }
                        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                                .addCategory(Intent.CATEGORY_OPENABLE)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                        try { startActivityForResult(pick, REQUEST_ATTACHMENT); }
                        catch (RuntimeException error) { showToast(R.string.attachment_failed); }
                    } else { showAttachmentActions(entries.get(which - 1)); }
                }).setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.menu_attachments, (dialog, which) ->
                        new AlertDialog.Builder(this).setMessage(R.string.attachment_help)
                                .setPositiveButton(android.R.string.ok, null).show()).show();
    }

    private void showAttachmentActions(NoteAttachments.Entry entry) {
        mFeatureDialog = new AlertDialog.Builder(this).setTitle(entry.name)
                .setItems(new String[] {getString(R.string.attachment_open), getString(R.string.attachment_remove)},
                        (dialog, which) -> {
                    if (which == 0) {
                        Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(entry.uri, entry.mime)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        view.setClipData(android.content.ClipData.newRawUri("attachment", entry.uri));
                        openAttachment(view);
                    } else {
                        mFeatureDialog = new AlertDialog.Builder(this).setMessage(R.string.attachment_remove_confirm)
                                .setNegativeButton(android.R.string.cancel, null)
                                .setPositiveButton(android.R.string.ok, (d, w) -> {
                                    java.util.ArrayList<NoteAttachments.Entry> values =
                                            NoteAttachments.decode(mWorkingNote.getAttachments());
                                    for (int i = values.size() - 1; i >= 0; i--) {
                                        if (values.get(i).uri.equals(entry.uri)) { values.remove(i); }
                                    }
                                    mWorkingNote.setAttachments(NoteAttachments.encode(values));
                                    scheduleWordCount();
                                }).show();
                    }
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == REQUEST_AI) {
            receiveAiResult(result, data);
            return;
        }
        if (request == REQUEST_ATTACHMENT && result == RESULT_OK && data != null && data.getData() != null) {
            if (!"content".equals(data.getData().getScheme())) { showToast(R.string.attachment_failed); return; }
            mAttachmentImport.load(data.getData());
        }
    }

    private void openAttachment(Intent view) {
        java.util.ArrayList<Intent> choices = new java.util.ArrayList<>();
        for (ResolveInfo match : getPackageManager().queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY)) {
            if (match.activityInfo.exported && !getPackageName().equals(match.activityInfo.packageName)) {
                choices.add(new Intent(view).setClassName(match.activityInfo.packageName, match.activityInfo.name));
            }
        }
        if (choices.isEmpty()) { showToast(R.string.attachment_no_viewer); return; }
        Intent chooser = Intent.createChooser(choices.remove(0), getString(R.string.attachment_open));
        chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, choices.toArray(new Intent[0]));
        try { startActivity(chooser); }
        catch (RuntimeException error) { showToast(R.string.attachment_no_viewer); }
    }

    public void consumeAttachmentResult() {
        if (mAttachmentImport == null || isFinishing() || mWorkingNote == null) { return; }
        NoteAttachments.Entry entry = mAttachmentImport.takeResult();
        if (mAttachmentImport.takeFailure()) { showToast(R.string.attachment_failed); }
        if (entry == null) { return; }
        java.util.ArrayList<NoteAttachments.Entry> values =
                NoteAttachments.decode(mWorkingNote.getAttachments());
        for (NoteAttachments.Entry old : values) {
            if (old.uri.equals(entry.uri)) { showToast(R.string.attachment_duplicate); return; }
        }
        if (values.size() >= NoteAttachments.MAX_COUNT) { showToast(R.string.attachment_limit); return; }
        values.add(entry);
        mWorkingNote.setAttachments(NoteAttachments.encode(values));
        scheduleWordCount();
        showAttachments();
    }

    private void updateTagsView() {
        int tags = mWorkingNote.getTags();
        mTagsView.setText(NoteTags.display(this, tags));
        mTagsView.setVisibility(tags == 0 ? View.GONE : View.VISIBLE);
        mTagsView.setContentDescription(mTagsView.getText());
    }

    private void updateTitleTextSize() {
        mTitleEditor.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                mNoteEditor.getTextSize() + 2 * getResources().getDisplayMetrics().scaledDensity);
    }

    private void showNewNoteTagPrompt() {
        if (isFinishing() || !mWorkingNote.isBlankNewNote()) {
            return;
        }
        if (mFeatureDialog != null && mFeatureDialog.isShowing()) {
            return;
        }
        // Each new note starts this flow once; restoring an existing draft does not restart it.
        mNewNoteTagPromptOpen = true;
        showTagChooser(true);
    }

    private void showTagChooser(boolean firstPrompt) {
        boolean[] checked = NoteTags.checked(mWorkingNote.getTags());
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(firstPrompt ? R.string.first_template_title : R.string.menu_note_tags)
                .setMultiChoiceItems(NoteTags.names(this), checked,
                        (dialog, which, selected) -> checked[which] = selected);
        builder.setPositiveButton(firstPrompt ? R.string.note_creation_next : android.R.string.ok,
                (dialog, which) -> {
                    mNewNoteTagPromptOpen = false;
                    mWorkingNote.setTags(NoteTags.fromChecked(checked));
                    updateTagsView();
                    if (firstPrompt && !NoteTemplate.forTags(mWorkingNote.getTags()).isEmpty()) {
                        // No tags or no matching templates: continue with the empty editor.
                        showTemplates(mWorkingNote.getTags(), true);
                    }
                });
        if (firstPrompt) {
            builder.setNegativeButton(android.R.string.cancel, (dialog, which) -> {
                mNewNoteTagPromptOpen = false;
            });
            builder.setOnCancelListener(dialog -> mNewNoteTagPromptOpen = false);
        } else {
            builder.setNegativeButton(android.R.string.cancel, null);
        }
        mFeatureDialog = builder.show();
    }

    private void showTemplatesForCurrentTags() {
        if (mWorkingNote.getTags() == 0) {
            mFeatureDialog = new AlertDialog.Builder(this)
                    .setTitle(R.string.template_choose_tag)
                    .setItems(NoteTags.names(this),
                            (dialog, which) -> showTemplates(1 << which))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        } else {
            showTemplates(mWorkingNote.getTags());
        }
    }

    private void showTemplates(int tags) {
        showTemplates(tags, false);
    }

    private void showTemplates(int tags, boolean creatingNote) {
        List<NoteTemplate> templates = NoteTemplate.forTags(tags);
        if (templates.isEmpty()) {
            showToast(R.string.template_none);
            return;
        }
        String[] titles = new String[templates.size()];
        for (int i = 0; i < titles.length; i++) {
            NoteTemplate template = templates.get(i);
            titles[i] = NoteTags.display(this, template.getTag()) + " · "
                    + template.getTitle(this);
        }
        mFeatureDialog = new AlertDialog.Builder(this)
                .setTitle(creatingNote ? R.string.choose_template : R.string.menu_use_template)
                .setItems(titles, (dialog, which) -> requestTemplate(templates.get(which)))
                .setNegativeButton(creatingNote ? R.string.blank_note : android.R.string.cancel, null)
                .show();
    }

    private void requestTemplate(NoteTemplate template) {
        getWorkingText();
        if (TextUtils.isEmpty(mWorkingNote.getContent())
                || mWorkingNote.getContent().trim().length() == 0) {
            applyTemplate(template, false);
            return;
        }
        mFeatureDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.menu_use_template)
                .setMessage(R.string.template_existing_content)
                .setPositiveButton(R.string.template_append,
                        (dialog, which) -> applyTemplate(template, true))
                .setNeutralButton(R.string.template_replace, (dialog, which) -> {
                    mFeatureDialog = new AlertDialog.Builder(this)
                            .setMessage(R.string.template_replace_confirm)
                            .setPositiveButton(android.R.string.ok,
                                    (confirmation, button) -> applyTemplate(template, false))
                            .setNegativeButton(android.R.string.cancel, null)
                            .show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void applyTemplate(NoteTemplate template, boolean append) {
        getWorkingText();
        String original = mWorkingNote.getContent();
        String body = template.getBody(this);
        boolean keepOriginal = append && !TextUtils.isEmpty(original);
        boolean checklist = template.isChecklist() || (keepOriginal
                && mWorkingNote.getCheckListMode() == TextNote.MODE_CHECK_LIST);
        // Mode listeners read the old view. Assign the new content after they complete.
        mWorkingNote.setCheckListMode(checklist ? TextNote.MODE_CHECK_LIST : 0);
        mWorkingNote.setWorkingText(keepOriginal ? original + "\n\n" + body : body);
        mWorkingNote.setTags(mWorkingNote.getTags() | template.getTag());
        mUserQuery = null;
        initNoteScreen();
    }

    @Override
    protected void onDestroy() {
        if(mMindMapDialog!=null){mMindMapDialog.dismiss();}
        if(mInlineMindMap!=null){mInlineMindMap.close();}
        View counter = findViewById(R.id.note_word_count);
        if (counter != null) { counter.removeCallbacks(mUpdateWordCount); }
        if (mFeatureDialog != null) {
            mFeatureDialog.dismiss();
        }
        super.onDestroy();
    }

    private void setReminder() {
        DateTimePickerDialog d = new DateTimePickerDialog(this, System.currentTimeMillis());
        d.setOnDateTimeSetListener(new OnDateTimeSetListener() {
            public void OnDateTimeSet(AlertDialog dialog, long date) {
                mWorkingNote.setAlertDate(date	, true);
            }
        });
        d.show();
    }

    /**
     * Share note to apps that support {@link Intent#ACTION_SEND} action
     * and {@text/plain} type
     */
    private void sendTo(Context context, String info) {
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.putExtra(Intent.EXTRA_TEXT, info);
        intent.setType("text/plain");
        context.startActivity(intent);
    }

    public void onClockAlertChanged(long date, boolean set) {
        /**
         * User could set clock to an unsaved note, so before setting the
         * alert clock, we should save the note first
         */
        if (!mWorkingNote.existInDatabase()) {
            saveNote();
        }
        if (mWorkingNote.getNoteId() > 0) {
            Intent intent = new Intent(this, AlarmReceiver.class);
            intent.setData(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, mWorkingNote.getNoteId()));
            PendingIntent pendingIntent = PendingIntent.getBroadcast(this, 0, intent, 0);
            AlarmManager alarmManager = ((AlarmManager) getSystemService(ALARM_SERVICE));
            showAlertHeader();
            if(!set) {
                alarmManager.cancel(pendingIntent);
            } else {
                alarmManager.set(AlarmManager.RTC_WAKEUP, date, pendingIntent);
            }
        } else {
            /**
             * There is the condition that user has input nothing (the note is
             * not worthy saving), we have no note id, remind the user that he
             * should input something
             */
            Log.e(TAG, "Clock alert setting error");
            showToast(R.string.error_note_empty_for_clock);
        }
    }

    public void onWidgetChanged() {
        updateWidget();
    }

    public void onEditTextDelete(int index, String text) {
        int childCount = mEditTextList.getChildCount();
        if (childCount == 1) {
            return;
        }

        for (int i = index + 1; i < childCount; i++) {
            ((NoteEditText) mEditTextList.getChildAt(i).findViewById(R.id.et_edit_text))
                    .setIndex(i - 1);
        }

        mEditTextList.removeViewAt(index);
        NoteEditText edit = null;
        if(index == 0) {
            edit = (NoteEditText) mEditTextList.getChildAt(0).findViewById(
                    R.id.et_edit_text);
        } else {
            edit = (NoteEditText) mEditTextList.getChildAt(index - 1).findViewById(
                    R.id.et_edit_text);
        }
        int length = edit.length();
        edit.append(text);
        edit.requestFocus();
        edit.setSelection(length);
    }

    public void onEditTextEnter(int index, String text) {
        /**
         * Should not happen, check for debug
         */
        if(index > mEditTextList.getChildCount()) {
            Log.e(TAG, "Index out of mEditTextList boundrary, should not happen");
        }

        View view = getListItem(text, index);
        mEditTextList.addView(view, index);
        NoteEditText edit = (NoteEditText) view.findViewById(R.id.et_edit_text);
        edit.requestFocus();
        edit.setSelection(0);
        for (int i = index + 1; i < mEditTextList.getChildCount(); i++) {
            ((NoteEditText) mEditTextList.getChildAt(i).findViewById(R.id.et_edit_text))
                    .setIndex(i);
        }
    }

    private void switchToListMode(String text) {
        mEditTextList.removeAllViews();
        String value = text == null ? "" : text;
        String[] items = value.split("\n", -1);
        boolean marked = value.contains(TAG_UNCHECKED) || value.contains(TAG_CHECKED);
        int index = 0;
        for (int i = 0; i < items.length; i++) {
            String item = items[i];
            boolean blankField = marked && TextUtils.isEmpty(item) && i < items.length - 1;
            if (!TextUtils.isEmpty(item) || blankField) {
                boolean task = item.startsWith(TAG_UNCHECKED) || item.startsWith(TAG_CHECKED);
                mEditTextList.addView(getListItem(item, index, !marked || task,
                        task || blankField));
                index++;
            }
        }
        mEditTextList.addView(getListItem("", index));
        mEditTextList.getChildAt(index).findViewById(R.id.et_edit_text).requestFocus();

        mNoteEditor.setVisibility(View.GONE);
        mEditTextList.setVisibility(View.VISIBLE);
    }

    private Spannable getHighlightQueryResult(String fullText, String userQuery) {
        SpannableString spannable = new SpannableString(fullText == null ? "" : fullText);
        if (!TextUtils.isEmpty(userQuery)) {
            mPattern = Pattern.compile(Pattern.quote(userQuery), Pattern.CASE_INSENSITIVE);
            Matcher m = mPattern.matcher(spannable);
            while (m.find()) {
                spannable.setSpan(
                        new BackgroundColorSpan(this.getResources().getColor(
                                R.color.user_query_highlight)), m.start(), m.end(),
                        Spannable.SPAN_INCLUSIVE_EXCLUSIVE);
            }
        }
        return spannable;
    }

    private View getListItem(String item, int index) {
        return getListItem(item, index, true, false);
    }

    private View getListItem(String item, int index, boolean checkable, boolean keepEmpty) {
        View view = LayoutInflater.from(this).inflate(R.layout.note_edit_list_item,
                mEditTextList, false);
        view.setTag(new ChecklistRow(checkable, keepEmpty));
        final NoteEditText edit = (NoteEditText) view.findViewById(R.id.et_edit_text);
        edit.setSaveEnabled(false);
        edit.setTextAppearance(this, TextAppearanceResources.getTexAppearanceResource(mFontSizeId));
        CheckBox cb = ((CheckBox) view.findViewById(R.id.cb_edit_item));
        cb.setSaveEnabled(false);
        cb.setOnCheckedChangeListener(new OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (isChecked) {
                    edit.setPaintFlags(edit.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
                } else {
                    edit.setPaintFlags(Paint.ANTI_ALIAS_FLAG | Paint.DEV_KERN_TEXT_FLAG);
                }
            }
        });

        if (item.startsWith(TAG_CHECKED)) {
            cb.setChecked(true);
            edit.setPaintFlags(edit.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
            item = item.substring(TAG_CHECKED.length(), item.length()).trim();
        } else if (item.startsWith(TAG_UNCHECKED)) {
            cb.setChecked(false);
            edit.setPaintFlags(Paint.ANTI_ALIAS_FLAG | Paint.DEV_KERN_TEXT_FLAG);
            item = item.substring(TAG_UNCHECKED.length(), item.length()).trim();
        }

        edit.addTextChangedListener(mCountWatcher);
        edit.setOnTextViewChangeListener(this);
        edit.setIndex(index);
        edit.setText(getHighlightQueryResult(item, mUserQuery));
        cb.setVisibility(checkable && (keepEmpty || !TextUtils.isEmpty(item))
                ? View.VISIBLE : View.GONE);
        edit.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence text, int start, int count, int after) { }

            public void onTextChanged(CharSequence text, int start, int before, int count) {
                cb.setVisibility(checkable && (keepEmpty || text.length() > 0)
                        ? View.VISIBLE : View.GONE);
            }

            public void afterTextChanged(Editable text) { }
        });
        return view;
    }

    public void onTextChange(int index, boolean hasText) {
        scheduleWordCount();
        if (index >= mEditTextList.getChildCount()) {
            Log.e(TAG, "Wrong index, should not happen");
            return;
        }
        View row = mEditTextList.getChildAt(index);
        ChecklistRow state = (ChecklistRow) row.getTag();
        EditText text = (EditText) row.findViewById(R.id.et_edit_text);
        row.findViewById(R.id.cb_edit_item).setVisibility(
                state.checkable && (text.length() > 0 || state.keepEmpty)
                        ? View.VISIBLE : View.GONE);
    }

    public void onCheckListModeChanged(int oldMode, int newMode) {
        if (newMode == TextNote.MODE_CHECK_LIST) {
            switchToListMode(mNoteEditor.getText().toString());
        } else {
            if (!getWorkingText()) {
                mWorkingNote.setWorkingText(mWorkingNote.getContent().replace(TAG_UNCHECKED + " ",
                        ""));
            }
            mNoteEditor.setText(getHighlightQueryResult(mWorkingNote.getContent(), mUserQuery));
            mEditTextList.setVisibility(View.GONE);
            mNoteEditor.setVisibility(View.VISIBLE);
        }
    }

    private boolean getWorkingText() {
        if (mInlineMindMap != null) mInlineMindMap.flush();
        mWorkingNote.setTitle(mTitleEditor.getText().toString());
        boolean hasChecked = false;
        if (mWorkingNote.getCheckListMode() == TextNote.MODE_CHECK_LIST) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < mEditTextList.getChildCount(); i++) {
                View view = mEditTextList.getChildAt(i);
                NoteEditText edit = (NoteEditText) view.findViewById(R.id.et_edit_text);
                ChecklistRow row = (ChecklistRow) view.getTag();
                if (!TextUtils.isEmpty(edit.getText()) || row.keepEmpty) {
                    if (!row.checkable) {
                        sb.append(edit.getText()).append("\n");
                    } else if (((CheckBox) view.findViewById(R.id.cb_edit_item)).isChecked()) {
                        sb.append(TAG_CHECKED).append(" ").append(edit.getText()).append("\n");
                        hasChecked = true;
                    } else {
                        sb.append(TAG_UNCHECKED).append(" ").append(edit.getText()).append("\n");
                    }
                }
            }
            mWorkingNote.setWorkingText(sb.toString());
        } else {
            mWorkingNote.setWorkingText(mNoteEditor.getText().toString());
        }
        return hasChecked;
    }

    /** Save the current draft before an agent transaction without moving the save checkpoint. */
    @Override
    public boolean prepareAgent() {
        return !isFinishing() && mAgentResumed && saveNoteOrShowError();
    }

    @Override
    public void reloadAgentNote() {
        if (isFinishing() || mWorkingNote == null) {
            return;
        }
        long id = mWorkingNote.getNoteId();
        if (!DataUtils.visibleInNoteDatabase(getContentResolver(), id, Notes.TYPE_NOTE)) {
            // A recycled note must not be recreated by this editor's exit autosave.
            mDiscardedOnExit = true;
            finish();
            return;
        }
        WorkingNote reloaded = WorkingNote.load(this, id);
        if (reloaded == null) {
            return;
        }
        mWorkingNote = reloaded;
        mWorkingNote.setOnSettingStatusChangedListener(this);
        mUserQuery = null;
        initNoteScreen();
        invalidateOptionsMenu();
    }
    @Override
    public long agentNoteId() {
        return mWorkingNote == null ? 0 : mWorkingNote.getNoteId();
    }

    @Override
    public boolean agentIsChecklist() {
        return mWorkingNote != null
                && mWorkingNote.getCheckListMode() == TextNote.MODE_CHECK_LIST;
    }

    @Override
    public String agentNoteTitle() {
        return mWorkingNote == null ? "" : mWorkingNote.getTitle();
    }

    @Override
    public String agentNoteBody() {
        getWorkingText();
        return mWorkingNote == null || mWorkingNote.getContent() == null
                ? "" : mWorkingNote.getContent();
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        return AgentUi.shortcut(this, event) || super.dispatchKeyEvent(event);
    }

    private boolean saveNote() {
        getWorkingText();
        boolean saved = mWorkingNote.saveNote();
        if (saved) {
            if (mAiState != null && mAiState.undoBefore != null) {
                try { mAiState.undoVersion = AiResultApplier.version(getContentResolver(), mWorkingNote.getNoteId()); }
                catch (RuntimeException failure) { mAiState.clearUndo(); }
            }
            /**
             * There are two modes from List view to edit view, open one note,
             * create/edit a node. Opening node requires to the original
             * position in the list when back from edit view, while creating a
             * new node requires to the top of the list. This code
             * {@link #RESULT_OK} is used to identify the create/edit state
             */
            setResult(RESULT_OK);
        }
        return saved;
    }

    private AiSessionStore.Session aiSnapshot() {
        return new AiSessionStore.Session(mWorkingNote.getTitle(), mWorkingNote.getContent(),
                mWorkingNote.getCheckListMode() == TextNote.MODE_CHECK_LIST, mWorkingNote.getNoteId(),
                AiResultApplier.version(getContentResolver(), mWorkingNote.getNoteId()),
                mWorkingNote.getFolderId(), mWorkingNote.getTags());
    }

    private void openAiAssistant() {
        if (mAttachmentImport != null && mAttachmentImport.isBusy()) { showToast(R.string.attachment_busy); return; }
        // Like onPause autosave, this does not advance the explicit-save checkpoint.
        if (!saveNoteOrShowError()) { return; }
        if (mWorkingNote.getContent() == null || mWorkingNote.getContent().trim().isEmpty()) {
            showToast(R.string.ai_input_invalid); return;
        }
        try {
            if (mAiState.pendingToken != null) { AiSessionStore.remove(mAiState.pendingToken); }
            mAiState.pendingToken = AiSessionStore.put(aiSnapshot());
            startActivityForResult(new Intent(this, AiPreviewActivity.class)
                    .putExtra(AiSessionStore.EXTRA_SESSION, mAiState.pendingToken), REQUEST_AI);
        } catch (RuntimeException error) { showToast(R.string.ai_failed); }
    }

    private void receiveAiResult(int result, Intent data) {
        if (mAiState == null) { return; }
        String pending = mAiState.pendingToken; mAiState.pendingToken = null;
        if (result != RESULT_OK || data == null || pending == null
                || !pending.equals(data.getStringExtra(AiSessionStore.EXTRA_SESSION))) {
            AiSessionStore.remove(pending); return;
        }
        AiSessionStore.Session source = AiSessionStore.get(pending);
        if (source == null || source.selection == null) { showToast(R.string.ai_expired); return; }
        getWorkingText();
        if (!AiResultApplier.matches(getContentResolver(), mWorkingNote, source)) {
            mFeatureDialog = new AlertDialog.Builder(this).setMessage(R.string.ai_conflict)
                    .setPositiveButton(R.string.ai_new_note, (dialog, which) -> {
                        try { startActivity(AiDraft.editorIntent(this, source)); }
                        catch (RuntimeException error) { showToast(R.string.ai_selection_invalid); }
                        finally { AiSessionStore.remove(pending); }
                    }).setNegativeButton(android.R.string.cancel, (dialog, which) -> AiSessionStore.remove(pending))
                    .setOnCancelListener(dialog -> AiSessionStore.remove(pending)).show();
            return;
        }
        String action = data.getStringExtra(AiSessionStore.EXTRA_ACTION);
        try {
            if (!"append".equals(action) && !"replace".equals(action)) { return; }
            AiSessionStore.Session before = aiSnapshot();
            AiResultApplier.apply(mWorkingNote, source.selection, "append".equals(action));
            mAiState.undoBefore = before; mAiState.undoAfter = aiSnapshot(); mAiState.undoVersion = source.version;
            mUserQuery = null; initNoteScreen(); invalidateOptionsMenu();
        } catch (RuntimeException error) { showToast(R.string.ai_checklist_new); }
        finally { AiSessionStore.remove(pending); }
    }

    private void undoAiChange() {
        if (mAiState == null || mAiState.undoBefore == null || mAiState.undoAfter == null) { return; }
        getWorkingText();
        AiSessionStore.Session after = mAiState.undoAfter;
        AiSessionStore.Session expected = new AiSessionStore.Session(after.title, after.body, after.checklist,
                after.noteId, mAiState.undoVersion, after.folder, after.tags);
        if (!AiResultApplier.matches(getContentResolver(), mWorkingNote, expected)) {
            showToast(R.string.ai_undo_conflict); return;
        }
        AiSessionStore.Session before = mAiState.undoBefore;
        mWorkingNote.setCheckListMode(before.checklist ? TextNote.MODE_CHECK_LIST : 0);
        mWorkingNote.setTitle(before.title); mWorkingNote.setWorkingText(before.body); mWorkingNote.setTags(before.tags);
        mAiState.clearUndo(); initNoteScreen(); invalidateOptionsMenu();
    }

    private void sendToDesktop() {
        getWorkingText();
        String content = mWorkingNote.getDisplayContent();
        if (TextUtils.isEmpty(content) || content.trim().length() == 0) {
            showToast(R.string.error_note_empty_for_send_to_desktop);
            return;
        }
        if (!saveNoteOrShowError()) {
            return;
        }

        long noteId = mWorkingNote.getNoteId();
        if (noteId <= 0) {
            showToast(R.string.note_save_failed);
            return;
        }
        Intent shortcutIntent = new Intent(this, NotesListActivity.class);
        shortcutIntent.setAction(NotesListActivity.ACTION_OPEN_NOTE_SHORTCUT);
        shortcutIntent.setData(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, noteId));
        shortcutIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        String title = makeShortcutIconTitle(content);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ShortcutManager manager = getSystemService(ShortcutManager.class);
            if (manager != null) {
                ShortcutInfo shortcut = new ShortcutInfo.Builder(this, "note-" + noteId)
                        .setShortLabel(title)
                        .setIcon(Icon.createWithResource(this, R.drawable.icon_app))
                        .setIntent(shortcutIntent)
                        .build();
                if (!manager.isRequestPinShortcutSupported()) {
                    new Thread(() -> {
                        boolean published = false;
                        try {
                            published = manager.addDynamicShortcuts(
                                    Collections.singletonList(shortcut));
                        } catch (RuntimeException e) {
                            Log.e(TAG, "Shortcut publish failed: "
                                    + e.getClass().getSimpleName());
                        }
                        final boolean available = published;
                        runOnUiThread(() -> showUnsupportedShortcutDialog(available));
                    }).start();
                    return;
                }
                new Thread(() -> {
                    try {
                        boolean requested = manager.requestPinShortcut(shortcut, null);
                        runOnUiThread(() -> {
                            if (requested) {
                                showToast(R.string.info_shortcut_requested);
                            } else {
                                showUnsupportedShortcutDialog(false);
                            }
                        });
                    } catch (RuntimeException e) {
                        Log.e(TAG, "Shortcut request failed: " + e.getClass().getSimpleName());
                        runOnUiThread(() -> showToast(R.string.error_shortcut_failed));
                    }
                }).start();
                return;
            }
            showUnsupportedShortcutDialog(false);
            return;
        }
        showToast(sendLegacyShortcut(shortcutIntent, title)
                ? R.string.info_shortcut_requested : R.string.error_shortcut_unsupported);
    }

    private void showUnsupportedShortcutDialog(boolean manualShortcutAvailable) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.error_shortcut_unsupported)
                .setMessage(manualShortcutAvailable ? R.string.shortcut_manual_alternative
                        : R.string.shortcut_widget_alternative)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private boolean sendLegacyShortcut(Intent shortcutIntent, String title) {
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo launcher = getPackageManager().resolveActivity(home,
                PackageManager.MATCH_DEFAULT_ONLY);
        if (launcher == null || launcher.activityInfo == null) {
            return false;
        }
        Intent sender = new Intent("com.android.launcher.action.INSTALL_SHORTCUT");
        sender.setPackage(launcher.activityInfo.packageName);
        if (getPackageManager().queryBroadcastReceivers(sender, 0).isEmpty()) {
            return false;
        }
        sender.putExtra(Intent.EXTRA_SHORTCUT_INTENT, shortcutIntent);
        sender.putExtra(Intent.EXTRA_SHORTCUT_NAME, title);
        sender.putExtra(Intent.EXTRA_SHORTCUT_ICON_RESOURCE,
                Intent.ShortcutIconResource.fromContext(this, R.drawable.icon_app));
        sender.putExtra("duplicate", false);
        sendBroadcast(sender);
        return true;
    }

    private String makeShortcutIconTitle(String content) {
        content = content.replace(TAG_CHECKED, "").replace(TAG_UNCHECKED, "")
                .replace('\n', ' ').trim();
        if (content.length() == 0) {
            return getString(R.string.app_name);
        }
        return content.length() > SHORTCUT_ICON_TITLE_MAX_LEN ? content.substring(0,
                SHORTCUT_ICON_TITLE_MAX_LEN) : content;
    }

    private void showToast(int resId) {
        showToast(resId, Toast.LENGTH_SHORT);
    }

    private void showToast(int resId, int duration) {
        Toast.makeText(this, resId, duration).show();
    }
}
