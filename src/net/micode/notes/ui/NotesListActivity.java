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
import android.app.AlertDialog;
import android.app.SearchManager;
import android.appwidget.AppWidgetManager;
import android.content.AsyncQueryHandler;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.ContentObserver;
import android.os.Handler;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Bundle;
import android.preference.PreferenceManager;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import net.micode.notes.tool.SafeLog;
import android.view.Display;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.View.OnClickListener;
import android.view.View.OnTouchListener;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.AdapterView.OnItemClickListener;
import android.widget.AdapterView.OnItemLongClickListener;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import net.micode.notes.R;
import net.micode.notes.data.Notes;
import net.micode.notes.model.RecycleBin;
import net.micode.notes.tool.RecycleBinEffects;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.gtask.remote.GTaskSyncService;
import net.micode.notes.model.WorkingNote;
import net.micode.notes.model.NoteTags;
import net.micode.notes.model.NoteOrdering;
import net.micode.notes.tool.BackupUtils;
import net.micode.notes.tool.DataUtils;
import net.micode.notes.tool.ResourceParser;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.HashSet;
import java.util.Map;
import java.lang.ref.WeakReference;
import java.util.ArrayList;

public class NotesListActivity extends Activity implements OnClickListener, OnItemLongClickListener {
    public static final String ACTION_OPEN_NOTE_SHORTCUT =
            "net.micode.notes.action.OPEN_NOTE_SHORTCUT";
    private static final int FOLDER_LIST_QUERY_TOKEN      = 1;

    private static final String PREFERENCE_ADD_INTRODUCTION = "net.micode.notes.introduction";

    private enum ListEditState {
        NOTE_LIST, SUB_FOLDER, CALL_RECORD_FOLDER
    };

    private ListEditState mState;

    private BackgroundQueryHandler mBackgroundQueryHandler;

    private NotesListAdapter mNotesListAdapter;

    private ListView mNotesListView;

    private Button mAddNewNote;

    private boolean mDispatch;

    private int mOriginY;

    private int mDispatchY;

    private TextView mTitleBar;

    private long mCurrentFolderId;

    private int mTagFilter;
    private Button mTagFilterButton;
    private int mQueryGeneration;
    private boolean mDestroyed;
    private boolean mRecycleBusy;
    private boolean mStarted;
    private int mSortMode;
    private ListQueryTask mListQueryTask;
    private boolean mPinBusy;
    private AlertDialog mFolderDialog, mSortDialog;
    private final Handler mListHandler = new Handler();
    private final Runnable mReloadList = () -> {
        if (mStarted && !mDestroyed && !mRecycleBusy && !mPinBusy) { startAsyncNotesListQuery(); }
    };
    private final ContentObserver mListObserver = new ContentObserver(mListHandler) {
        @Override public void onChange(boolean selfChange) {
            mListHandler.removeCallbacks(mReloadList);
            mListHandler.postDelayed(mReloadList, 120);
        }
    };

    private ContentResolver mContentResolver;

    private SelectionController mSelectionController;

    private static final String TAG = "NotesListActivity";

    public static final int NOTES_LISTVIEW_SCROLL_RATE = 30;

    private static final String NORMAL_SELECTION = NoteColumns.PARENT_ID + "=?";

    private static final String ROOT_FOLDER_SELECTION = "(" + NoteColumns.TYPE + "<>"
            + Notes.TYPE_SYSTEM + " AND " + NoteColumns.PARENT_ID + "=?)" + " OR ("
            + NoteColumns.ID + "=" + Notes.ID_CALL_RECORD_FOLDER + " AND "
            + NoteColumns.NOTES_COUNT + ">0)";

    private final static int REQUEST_CODE_OPEN_NODE = 102;
    private final static int REQUEST_CODE_NEW_NODE  = 103;
    private final static int REQUEST_CODE_EXPORT_TEXT = 104;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.note_list);
        AgentUi.install(this);
        DropdownMenu.bindOptionsButton(this);
        mSortMode = NoteOrdering.load(this);
        initResources();
        if (savedInstanceState != null) {
            mTagFilter = savedInstanceState.getInt("tag_filter") & NoteTags.ALL;
        }
        updateTagFilterButton();

        /**
         * Insert an introduction when user firstly use this application
         */
        setAppInfoFromRawRes();
        if (savedInstanceState == null) {
            openNoteFromShortcut(getIntent());
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        openNoteFromShortcut(intent);
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        return AgentUi.shortcut(this, event) || super.dispatchKeyEvent(event);
    }

    private void openNoteFromShortcut(Intent intent) {
        if (intent == null || !ACTION_OPEN_NOTE_SHORTCUT.equals(intent.getAction())) {
            return;
        }
        intent.setAction(Intent.ACTION_MAIN);
        Uri uri = intent.getData();
        if (uri == null || !"content".equals(uri.getScheme())
                || !Notes.AUTHORITY.equals(uri.getAuthority())
                || uri.getPathSegments().size() != 2
                || !"note".equals(uri.getPathSegments().get(0))) {
            return;
        }
        long noteId;
        try {
            noteId = ContentUris.parseId(uri);
        } catch (NumberFormatException e) {
            return;
        }
        if (noteId <= 0 || !DataUtils.visibleInNoteDatabase(getContentResolver(), noteId,
                Notes.TYPE_NOTE)) {
            Toast.makeText(this, R.string.error_note_not_exist, Toast.LENGTH_SHORT).show();
            return;
        }
        Intent edit = new Intent(this, NoteEditActivity.class);
        edit.setAction(Intent.ACTION_VIEW);
        edit.putExtra(Intent.EXTRA_UID, noteId);
        startActivityForResult(edit, REQUEST_CODE_OPEN_NODE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQUEST_CODE_EXPORT_TEXT) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                exportNoteToText(data.getData());
            }
        } else if (resultCode == RESULT_OK
                && (requestCode == REQUEST_CODE_OPEN_NODE || requestCode == REQUEST_CODE_NEW_NODE)) {
            mNotesListAdapter.changeCursor(null);
        } else {
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    private void setAppInfoFromRawRes() {
        SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(this);
        if (!sp.getBoolean(PREFERENCE_ADD_INTRODUCTION, false)) {
            StringBuilder sb = new StringBuilder();
            InputStream in = null;
            try {
                 in = getResources().openRawResource(R.raw.introduction);
                if (in != null) {
                    InputStreamReader isr = new InputStreamReader(in);
                    BufferedReader br = new BufferedReader(isr);
                    char [] buf = new char[1024];
                    int len = 0;
                    while ((len = br.read(buf)) > 0) {
                        sb.append(buf, 0, len);
                    }
                } else {
                    Log.e(TAG, "Read introduction file error");
                    return;
                }
            } catch (IOException e) {
                SafeLog.error(TAG, "Operation failed", e);
                return;
            } finally {
                if(in != null) {
                    try {
                        in.close();
                    } catch (IOException e) {
                        // TODO Auto-generated catch block
                        SafeLog.error(TAG, "Operation failed", e);
                    }
                }
            }

            WorkingNote note = WorkingNote.createEmptyNote(this, Notes.ID_ROOT_FOLDER,
                    AppWidgetManager.INVALID_APPWIDGET_ID, Notes.TYPE_WIDGET_INVALIDE,
                    ResourceParser.RED);
            note.setWorkingText(sb.toString());
            if (note.saveNote()) {
                sp.edit().putBoolean(PREFERENCE_ADD_INTRODUCTION, true).apply();
            } else {
                Log.e(TAG, "Save introduction note error");
                return;
            }
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        mStarted = true;
        mSortMode = NoteOrdering.load(this);
        mContentResolver.registerContentObserver(Notes.CONTENT_NOTE_URI, true, mListObserver);
        startAsyncNotesListQuery();
    }

    @Override protected void onStop() {
        mStarted = false;
        mContentResolver.unregisterContentObserver(mListObserver);
        mListHandler.removeCallbacks(mReloadList);
        ++mQueryGeneration;
        if (mListQueryTask != null) { mListQueryTask.cancel(false); }
        super.onStop();
    }

    private void initResources() {
        mContentResolver = this.getContentResolver();
        mBackgroundQueryHandler = new BackgroundQueryHandler(this);
        mCurrentFolderId = Notes.ID_ROOT_FOLDER;
        mNotesListView = (ListView) findViewById(R.id.notes_list);
        mNotesListView.addFooterView(LayoutInflater.from(this).inflate(R.layout.note_list_footer, null),
                null, false);
        mNotesListView.setOnItemClickListener(new OnListItemClickListener());
        mNotesListView.setOnItemLongClickListener(this);
        mNotesListAdapter = new NotesListAdapter(this);
        mNotesListView.setAdapter(mNotesListAdapter);
        mTagFilterButton = (Button) findViewById(R.id.filter_tags);
        mTagFilterButton.setOnClickListener(view -> showTagFilter());
        mAddNewNote = (Button) findViewById(R.id.btn_new_note);
        mAddNewNote.setOnClickListener(this);
        mAddNewNote.setOnTouchListener(new NewNoteOnTouchListener());
        mDispatch = false;
        mDispatchY = 0;
        mOriginY = 0;
        mTitleBar = (TextView) findViewById(R.id.tv_title_bar);
        mState = ListEditState.NOTE_LIST;
        mSelectionController = new SelectionController();
    }

    /** One management mode for touch and mouse: long press selects, ordinary taps then toggle. */
    private final class SelectionController {
        SelectionController() {
            findViewById(R.id.selection_cancel).setOnClickListener(view -> finish());
            findViewById(R.id.selection_all).setOnClickListener(view -> {
                if (isListBusy()) { return; }
                mNotesListAdapter.selectAll(!mNotesListAdapter.isAllSelected());
                refresh();
            });
            findViewById(R.id.selection_pin).setOnClickListener(view -> pinSelected());
            findViewById(R.id.selection_rename).setOnClickListener(view -> {
                if (!isListBusy()) { showCreateOrModifyFolderDialog(false); }
            });
            findViewById(R.id.selection_move).setOnClickListener(view -> {
                if (!isListBusy() && mNotesListAdapter.canMoveSelected()) { startQueryDestinationFolders(); }
            });
            findViewById(R.id.selection_delete).setOnClickListener(view -> confirmDelete());
        }

        void select(int position, boolean checked) {
            if (isListBusy()) { return; }
            if (!mNotesListAdapter.isInChoiceMode()) { mNotesListAdapter.setChoiceMode(true); }
            mNotesListAdapter.setCheckedItem(position, checked);
            refresh();
        }

        void finish() {
            mNotesListAdapter.setChoiceMode(false);
            mBackgroundQueryHandler.cancelOperation(FOLDER_LIST_QUERY_TOKEN);
            refresh();
        }

        void refresh() {
            boolean active = mNotesListAdapter.isInChoiceMode();
            boolean enabled = active && mNotesListAdapter.getSelectedCount() > 0 && !isListBusy();
            findViewById(R.id.selection_header).setVisibility(active ? View.VISIBLE : View.GONE);
            findViewById(R.id.selection_actions).setVisibility(active ? View.VISIBLE : View.GONE);
            mTagFilterButton.setVisibility(active ? View.GONE : View.VISIBLE);
            mAddNewNote.setVisibility(!active && mState != ListEditState.CALL_RECORD_FOLDER ? View.VISIBLE : View.GONE);
            mAddNewNote.setEnabled(!isListBusy());
            mTagFilterButton.setEnabled(!isListBusy());
            findViewById(R.id.more_options).setVisibility(active ? View.GONE : View.VISIBLE);
            findViewById(R.id.more_options).setEnabled(!isListBusy());
            ((TextView) findViewById(R.id.selection_count)).setText(
                    getResources().getQuantityString(R.plurals.selection_count,
                            mNotesListAdapter.getSelectedCount(), mNotesListAdapter.getSelectedCount()));
            Button all = (Button) findViewById(R.id.selection_all);
            all.setText(mNotesListAdapter.isAllSelected() ? R.string.menu_deselect_all : R.string.menu_select_all);
            all.setEnabled(!isListBusy());
            Button pin = (Button) findViewById(R.id.selection_pin);
            pin.setText(mNotesListAdapter.allSelectedPinned() ? R.string.menu_unpin_note : R.string.menu_pin_note);
            pin.setEnabled(enabled);
            View rename = findViewById(R.id.selection_rename);
            rename.setVisibility(mNotesListAdapter.getSingleSelectedFolder(NotesListActivity.this) != null
                    ? View.VISIBLE : View.GONE);
            rename.setEnabled(enabled);
            View move = findViewById(R.id.selection_move);
            move.setVisibility(mNotesListAdapter.canMoveSelected()
                    && DataUtils.getUserFolderCount(mContentResolver) > 0 ? View.VISIBLE : View.GONE);
            move.setEnabled(enabled);
            findViewById(R.id.selection_delete).setEnabled(enabled);
            invalidateOptionsMenu();
        }

        private void confirmDelete() {
            if (isListBusy()) { return; }
            final HashSet<Long> ids = mNotesListAdapter.getSelectedItemIds();
            if (ids.isEmpty()) { return; }
            mFolderDialog = new AlertDialog.Builder(NotesListActivity.this)
                    .setTitle(R.string.alert_title_delete)
                    .setMessage(getResources().getQuantityString(mNotesListAdapter.hasSelectedFolders()
                            ? R.plurals.selection_delete_folders : R.plurals.selection_delete_notes, ids.size(), ids.size()))
                    .setPositiveButton(android.R.string.ok, (dialog, which) -> recycleItems(ids))
                    .setNegativeButton(android.R.string.cancel, null).show();
        }
    }

    private boolean isListBusy() { return mRecycleBusy || mPinBusy || mDestroyed; }

    private class NewNoteOnTouchListener implements OnTouchListener {

        public boolean onTouch(View v, MotionEvent event) {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN: {
                    Display display = getWindowManager().getDefaultDisplay();
                    int screenHeight = display.getHeight();
                    int newNoteViewHeight = mAddNewNote.getHeight();
                    int start = screenHeight - newNoteViewHeight;
                    int eventY = start + (int) event.getY();
                    /**
                     * Minus TitleBar's height
                     */
                    if (mState == ListEditState.SUB_FOLDER) {
                        eventY -= mTitleBar.getHeight();
                        start -= mTitleBar.getHeight();
                    }
                    /**
                     * HACKME:When click the transparent part of "New Note" button, dispatch
                     * the event to the list view behind this button. The transparent part of
                     * "New Note" button could be expressed by formula y=-0.12x+94（Unit:pixel）
                     * and the line top of the button. The coordinate based on left of the "New
                     * Note" button. The 94 represents maximum height of the transparent part.
                     * Notice that, if the background of the button changes, the formula should
                     * also change. This is very bad, just for the UI designer's strong requirement.
                     */
                    if (event.getY() < (event.getX() * (-0.12) + 94)) {
                        View view = mNotesListView.getChildAt(mNotesListView.getChildCount() - 1
                                - mNotesListView.getFooterViewsCount());
                        if (view != null && view.getBottom() > start
                                && (view.getTop() < (start + 94))) {
                            mOriginY = (int) event.getY();
                            mDispatchY = eventY;
                            event.setLocation(event.getX(), mDispatchY);
                            mDispatch = true;
                            return mNotesListView.dispatchTouchEvent(event);
                        }
                    }
                    break;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (mDispatch) {
                        mDispatchY += (int) event.getY() - mOriginY;
                        event.setLocation(event.getX(), mDispatchY);
                        return mNotesListView.dispatchTouchEvent(event);
                    }
                    break;
                }
                default: {
                    if (mDispatch) {
                        event.setLocation(event.getX(), mDispatchY);
                        mDispatch = false;
                        return mNotesListView.dispatchTouchEvent(event);
                    }
                    break;
                }
            }
            return false;
        }

    };

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("tag_filter", mTagFilter);
    }

    private void updateTagFilterButton() {
        mTagFilterButton.setText(mTagFilter == 0 ? getString(R.string.filter_all_tags)
                : getString(R.string.filter_selected_tags, NoteTags.display(this, mTagFilter)));
    }

    private void showTagFilter() {
        boolean[] checked = NoteTags.checked(mTagFilter);
        new AlertDialog.Builder(this)
                .setTitle(R.string.filter_tags_title)
                .setMultiChoiceItems(NoteTags.names(this), checked,
                        (dialog, which, selected) -> checked[which] = selected)
                .setPositiveButton(android.R.string.ok,
                        (dialog, which) -> applyTagFilter(NoteTags.fromChecked(checked)))
                .setNeutralButton(R.string.filter_tags_clear,
                        (dialog, which) -> applyTagFilter(0))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void applyTagFilter(int tags) {
        NoteTags.validate(tags);
        mSelectionController.finish();
        mTagFilter = tags;
        mCurrentFolderId = Notes.ID_ROOT_FOLDER;
        mState = ListEditState.NOTE_LIST;
        mTitleBar.setVisibility(View.GONE);
        mAddNewNote.setVisibility(View.VISIBLE);
        updateTagFilterButton();
        startAsyncNotesListQuery();
    }

    private void startAsyncNotesListQuery() {
        String selection = (mCurrentFolderId == Notes.ID_ROOT_FOLDER) ? ROOT_FOLDER_SELECTION
                : NORMAL_SELECTION;
        selection = "(" + selection + ") AND " + RecycleBin.ACTIVE;
        String[] arguments = { String.valueOf(mCurrentFolderId) };
        if (mTagFilter != 0) {
            // A category spans folders. Exclude tombstones and notes inside trashed folders.
            selection = NoteTags.filterSelection();
            arguments = NoteTags.filterArguments(mTagFilter);
        }
        mListHandler.removeCallbacks(mReloadList);
        if (mListQueryTask != null) { mListQueryTask.cancel(false); }
        mListQueryTask = new ListQueryTask(this, ++mQueryGeneration, selection, arguments, mSortMode);
        mListQueryTask.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private static final class BackgroundQueryHandler extends AsyncQueryHandler {
        private final WeakReference<NotesListActivity> owner;
        BackgroundQueryHandler(NotesListActivity activity) {
            super(activity.getContentResolver());
            owner = new WeakReference<>(activity);
        }
        @Override protected void onQueryComplete(int token, Object cookie, Cursor cursor) {
            NotesListActivity activity = owner.get();
            if (activity == null || activity.mDestroyed || !activity.mStarted || activity.isFinishing()
                    || !activity.mNotesListAdapter.isInChoiceMode() || activity.isListBusy()
                    || !activity.mNotesListAdapter.canMoveSelected()
                    || !activity.mNotesListAdapter.getSelectedItemIds().equals(cookie)
                    || token != FOLDER_LIST_QUERY_TOKEN || cursor == null || cursor.getCount() == 0) {
                if (cursor != null) { cursor.close(); }
                return;
            }
            activity.showFolderListMenu(cursor, activity.mNotesListAdapter.getSelectedItemIds());
        }
    }

    private static final class ListQueryTask extends AsyncTask<Void, Void, Cursor> {
        private final WeakReference<NotesListActivity> mOwner;
        private final ContentResolver mResolver;
        private final int mGeneration, mMode;
        private final String mSelection;
        private final String[] mArguments;
        private final java.util.Locale mLocale;
        ListQueryTask(NotesListActivity owner, int generation, String selection, String[] args, int mode) {
            mOwner = new WeakReference<NotesListActivity>(owner);
            mResolver = owner.mContentResolver;
            mGeneration = generation; mSelection = selection; mArguments = args.clone(); mMode = mode;
            mLocale = owner.getResources().getConfiguration().locale;
        }
        protected Cursor doInBackground(Void... unused) {
            if (isCancelled()) { return null; }
            try {
                return NoteOrdering.query(mResolver, NoteItemData.PROJECTION, mSelection, mArguments, mMode, mLocale);
            } catch (RuntimeException failure) {
                SafeLog.error(TAG, "Load ordered notes failed", failure);
                return null;
            } catch (OutOfMemoryError failure) {
                Log.e(TAG, "Insufficient memory for title sorting");
                return null;
            }
        }
        protected void onPostExecute(Cursor cursor) {
            NotesListActivity owner = mOwner.get();
            if (owner == null || owner.mDestroyed || !owner.mStarted || (owner.mRecycleBusy || owner.mPinBusy)
                    || mGeneration != owner.mQueryGeneration) {
                if (cursor != null) { cursor.close(); }
                return;
            }
            if (cursor == null) {
                Toast.makeText(owner, R.string.note_list_load_failed, Toast.LENGTH_SHORT).show();
                return;
            }
            owner.mNotesListAdapter.changeCursor(cursor);
            owner.mSelectionController.refresh();
        }
        protected void onCancelled(Cursor cursor) { if (cursor != null) { cursor.close(); } }
    }

    private void pinSelected() {
        if (isListBusy() || mNotesListAdapter.getSelectedCount() == 0) { return; }
        Map<Long, Boolean> expected = mNotesListAdapter.getSelectedPinStates();
        boolean pinned = !mNotesListAdapter.allSelectedPinned();
        mPinBusy = true;
        mSelectionController.refresh();
        new PinTask(this, expected, pinned).execute();
    }

    private static final class PinTask extends AsyncTask<Void, Void, Boolean> {
        private final WeakReference<NotesListActivity> mOwner;
        private final ContentResolver mResolver;
        private final Map<Long, Boolean> mExpected;
        private final boolean mPinned;

        PinTask(NotesListActivity owner, Map<Long, Boolean> expected, boolean pinned) {
            mOwner = new WeakReference<NotesListActivity>(owner);
            mResolver = owner.mContentResolver;
            mExpected = expected;
            mPinned = pinned;
        }

        protected Boolean doInBackground(Void... unused) {
            return NoteOrdering.setPinned(mResolver, mExpected, mPinned);
        }

        protected void onPostExecute(Boolean success) {
            NotesListActivity owner = mOwner.get();
            if (owner == null || owner.mDestroyed || owner.isFinishing()) { return; }
            owner.mPinBusy = false;
            if (success) { owner.mSelectionController.finish(); }
            else {
                owner.mSelectionController.refresh();
                Toast.makeText(owner, R.string.pin_state_failed, Toast.LENGTH_SHORT).show();
            }
            if (owner.mStarted) { owner.startAsyncNotesListQuery(); }
        }
    }

    private void showSortDialog() {
        mSortDialog = new AlertDialog.Builder(this).setTitle(R.string.menu_sort_notes)
                .setSingleChoiceItems(R.array.note_sort_modes, mSortMode, (dialog, which) -> {
                    if (!NoteOrdering.save(this, which)) {
                        Toast.makeText(this, R.string.sort_preference_failed, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    mSortMode = which;
                    mSelectionController.finish();
                    startAsyncNotesListQuery();
                    dialog.dismiss();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void showFolderListMenu(Cursor cursor, final HashSet<Long> ids) {
        AlertDialog.Builder builder = new AlertDialog.Builder(NotesListActivity.this);
        builder.setTitle(R.string.menu_title_select_folder);
        final FoldersListAdapter adapter = new FoldersListAdapter(this, cursor);
        builder.setAdapter(adapter, new DialogInterface.OnClickListener() {

            public void onClick(DialogInterface dialog, int which) {
                if (!DataUtils.batchMoveToFolder(mContentResolver,
                        ids, adapter.getItemId(which))) {
                    Toast.makeText(NotesListActivity.this, R.string.note_move_failed,
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                Toast.makeText(
                        NotesListActivity.this,
                        getString(R.string.format_move_notes_to_folder,
                                ids.size(),
                                adapter.getFolderName(NotesListActivity.this, which)),
                        Toast.LENGTH_SHORT).show();
                mSelectionController.finish();
                startAsyncNotesListQuery();
            }
        });
        builder.setOnDismissListener(dialog -> adapter.changeCursor(null));
        mFolderDialog = builder.show();
    }

    private void createNewNote() {
        Intent intent = new Intent(this, NoteEditActivity.class);
        intent.setAction(Intent.ACTION_INSERT_OR_EDIT);
        intent.putExtra(Notes.INTENT_EXTRA_FOLDER_ID, mCurrentFolderId);
        intent.putExtra(Notes.INTENT_EXTRA_TAGS, mTagFilter);
        this.startActivityForResult(intent, REQUEST_CODE_NEW_NODE);
    }

    private void recycleItems(HashSet<Long> ids) {
        if (isListBusy() || ids.isEmpty()) { return; }
        mRecycleBusy = true;
        mSelectionController.refresh();
        new RecycleTask(this, ids).execute();
    }

    @Override
    protected void onDestroy() {
        mDestroyed = true;
        mBackgroundQueryHandler.cancelOperation(FOLDER_LIST_QUERY_TOKEN);
        if (mListQueryTask != null) { mListQueryTask.cancel(false); }
        if (mFolderDialog != null) { mFolderDialog.dismiss(); }
        if (mSortDialog != null) { mSortDialog.dismiss(); }
        mNotesListAdapter.changeCursor(null);
        super.onDestroy();
    }

    private static final class RecycleTask extends AsyncTask<Void, Void, RecycleBin.Result> {
        private final WeakReference<NotesListActivity> mOwner;
        private final Context mContext;
        private final ContentResolver mResolver;
        private final HashSet<Long> mIds;
        private boolean mEffectsOk;

        RecycleTask(NotesListActivity owner, HashSet<Long> ids) {
            mOwner = new WeakReference<NotesListActivity>(owner);
            mContext = owner.getApplicationContext();
            mResolver = owner.mContentResolver;
            mIds = new HashSet<Long>(ids);
        }

        protected RecycleBin.Result doInBackground(Void... unused) {
            RecycleBin.Result result = RecycleBin.trash(mResolver, mIds);
            mEffectsOk = !result.success || RecycleBinEffects.apply(mContext, result, false);
            return result;
        }

        protected void onPostExecute(RecycleBin.Result result) {
            NotesListActivity owner = mOwner.get();
            if (owner == null || owner.mDestroyed || owner.isFinishing()) {
                return;
            }
            owner.mRecycleBusy = false;
            if (!result.success) {
                owner.mSelectionController.refresh();
                Toast.makeText(owner, R.string.note_delete_failed, Toast.LENGTH_SHORT).show();
                owner.startAsyncNotesListQuery();
                return;
            }
            if (!mEffectsOk) {
                Toast.makeText(owner, R.string.recycle_effect_failed, Toast.LENGTH_SHORT).show();
            }
            owner.mSelectionController.finish();
            owner.startAsyncNotesListQuery();
        }
    }

    private void openNode(NoteItemData data) {
        Intent intent = new Intent(this, NoteEditActivity.class);
        intent.setAction(Intent.ACTION_VIEW);
        intent.putExtra(Intent.EXTRA_UID, data.getId());
        this.startActivityForResult(intent, REQUEST_CODE_OPEN_NODE);
    }

    private void openFolder(NoteItemData data) {
        mCurrentFolderId = data.getId();
        startAsyncNotesListQuery();
        if (data.getId() == Notes.ID_CALL_RECORD_FOLDER) {
            mState = ListEditState.CALL_RECORD_FOLDER;
            mAddNewNote.setVisibility(View.GONE);
        } else {
            mState = ListEditState.SUB_FOLDER;
        }
        if (data.getId() == Notes.ID_CALL_RECORD_FOLDER) {
            mTitleBar.setText(R.string.call_record_folder_name);
        } else {
            mTitleBar.setText(data.getSnippet());
        }
        mTitleBar.setVisibility(View.VISIBLE);
    }

    public void onClick(View v) {
        if (isListBusy()) { return; }
        switch (v.getId()) {
            case R.id.btn_new_note:
                createNewNote();
                break;
            default:
                break;
        }
    }

    private void hideSoftInput(View view) {
        InputMethodManager inputMethodManager = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        inputMethodManager.hideSoftInputFromWindow(view.getWindowToken(), 0);
    }

    private void showCreateOrModifyFolderDialog(final boolean create) {
        final NoteItemData target = create ? null : mNotesListAdapter.getSingleSelectedFolder(this);
        if (!create && (target == null || target.getType() != Notes.TYPE_FOLDER || target.getId() <= 0)) {
            return;
        }
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_edit_text, null);
        EditText nameInput = (EditText) view.findViewById(R.id.et_foler_name);
        nameInput.setText(create ? "" : target.getSnippet());
        nameInput.selectAll();
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(create ? R.string.menu_create_folder : R.string.menu_rename_folder)
                .setView(view).setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, (ignored, which) -> hideSoftInput(nameInput)).create();
        mFolderDialog = dialog;
        dialog.show();
        Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        positive.setEnabled(nameInput.getText().toString().trim().length() > 0);
        positive.setOnClickListener(button -> {
            String name = nameInput.getText().toString().trim();
            if (name.length() == 0) { return; }
            try {
                if (NoteOrdering.folderNameExists(mContentResolver, name, create ? 0 : target.getId())) {
                    nameInput.setError(getString(R.string.folder_exist, name));
                    return;
                }
                boolean saved;
                if (create) {
                    ContentValues values = new ContentValues();
                    values.put(NoteColumns.SNIPPET, name);
                    values.put(NoteColumns.TYPE, Notes.TYPE_FOLDER);
                    values.put(NoteColumns.PARENT_ID, mCurrentFolderId);
                    values.put(NoteColumns.LOCAL_MODIFIED, 1);
                    saved = mContentResolver.insert(Notes.CONTENT_NOTE_URI, values) != null;
                } else {
                    saved = NoteOrdering.renameFolder(mContentResolver, target.getId(), target.getSnippet(), name);
                }
                if (!saved) { nameInput.setError(getString(R.string.folder_save_failed)); return; }
            } catch (RuntimeException failure) {
                SafeLog.error(TAG, "Save folder name failed", failure);
                nameInput.setError(getString(R.string.folder_save_failed));
                return;
            }
            hideSoftInput(nameInput);
            dialog.dismiss();
            if (!create) { mSelectionController.finish(); }
            startAsyncNotesListQuery();
        });
        nameInput.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                positive.setEnabled(s.toString().trim().length() > 0);
            }
            public void afterTextChanged(Editable s) { }
        });
        nameInput.requestFocus();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
    }

    @Override
    public void onBackPressed() {
        if (mNotesListAdapter.isInChoiceMode()) {
            mSelectionController.finish();
            return;
        }
        switch (mState) {
            case SUB_FOLDER:
                mCurrentFolderId = Notes.ID_ROOT_FOLDER;
                mState = ListEditState.NOTE_LIST;
                startAsyncNotesListQuery();
                mTitleBar.setVisibility(View.GONE);
                break;
            case CALL_RECORD_FOLDER:
                mCurrentFolderId = Notes.ID_ROOT_FOLDER;
                mState = ListEditState.NOTE_LIST;
                mAddNewNote.setVisibility(View.VISIBLE);
                mTitleBar.setVisibility(View.GONE);
                startAsyncNotesListQuery();
                break;
            case NOTE_LIST:
                super.onBackPressed();
                break;
            default:
                break;
        }
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        menu.clear();
        if (mNotesListAdapter.isInChoiceMode() || isListBusy()) { return false; }
        if (mState == ListEditState.NOTE_LIST) {
            getMenuInflater().inflate(R.menu.note_list, menu);
            // set sync or sync_cancel
            menu.findItem(R.id.menu_sync).setTitle(
                    GTaskSyncService.isSyncing() ? R.string.menu_sync_cancel : R.string.menu_sync);
        } else if (mState == ListEditState.SUB_FOLDER) {
            getMenuInflater().inflate(R.menu.sub_folder, menu);
        } else if (mState == ListEditState.CALL_RECORD_FOLDER) {
            getMenuInflater().inflate(R.menu.call_record_folder, menu);
        } else {
            Log.e(TAG, "Wrong state:" + mState);
        }
        menu.add(Menu.NONE, R.id.menu_sort_notes, Menu.NONE, R.string.menu_sort_notes);
        menu.add(Menu.NONE, R.id.menu_ocr_import, Menu.NONE, R.string.ocr_title);
        menu.add(Menu.NONE, R.id.menu_ai_agent, Menu.NONE, AgentUi.visibilityMenuTitle(this));
        MenuItem recycle = menu.add(Menu.NONE, R.id.menu_recycle_bin, Menu.NONE,
                R.string.recycle_title);
        try {
            int count = RecycleBin.count(mContentResolver);
            recycle.setTitle(getResources().getQuantityString(R.plurals.recycle_menu_count, count, count));
        } catch (RuntimeException error) {
            SafeLog.error(TAG, "Count recycle bin failed", error);
        }
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == R.id.menu_ai_agent) {
            AgentUi.toggleAssistantVisibility(this);
            return true;
        }
        if (item.getItemId() == R.id.menu_sort_notes) {
            showSortDialog();
            return true;
        }
        if (item.getItemId() == R.id.menu_ocr_import) {
            Intent intent = new Intent(this, OcrImportActivity.class);
            intent.putExtra(Notes.INTENT_EXTRA_FOLDER_ID, mCurrentFolderId);
            intent.putExtra(Notes.INTENT_EXTRA_TAGS, mTagFilter);
            startActivity(intent);
            return true;
        }
        if (item.getItemId() == R.id.menu_recycle_bin) {
            startActivity(new Intent(this, RecycleBinActivity.class));
            return true;
        }
        switch (item.getItemId()) {
            case R.id.menu_new_folder: {
                showCreateOrModifyFolderDialog(true);
                break;
            }
            case R.id.menu_export_text: {
                exportNoteToText();
                break;
            }
            case R.id.menu_sync: {
                if (isSyncMode()) {
                    if (TextUtils.equals(item.getTitle(), getString(R.string.menu_sync))) {
                        GTaskSyncService.startSync(this);
                    } else {
                        GTaskSyncService.cancelSync(this);
                    }
                } else {
                    startPreferenceActivity();
                }
                break;
            }
            case R.id.menu_setting: {
                startPreferenceActivity();
                break;
            }
            case R.id.menu_new_note: {
                createNewNote();
                break;
            }
            case R.id.menu_search:
                onSearchRequested();
                break;
            default:
                break;
        }
        return true;
    }

    @Override
    public boolean onSearchRequested() {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(R.string.search_hint);
        new AlertDialog.Builder(this).setTitle(R.string.menu_search).setView(input)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.menu_search, (dialog, which) ->
                        showSearchResults(input.getText().toString().trim()))
                .show();
        return true;
    }

    private void showSearchResults(final String query) {
        if (TextUtils.isEmpty(query)) {
            return;
        }
        Uri uri = Uri.parse("content://" + Notes.AUTHORITY + "/search").buildUpon()
                .appendQueryParameter("pattern", query).build();
        final ArrayList<Long> ids = new ArrayList<Long>();
        final ArrayList<String> titles = new ArrayList<String>();
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null) {
                int idColumn = cursor.getColumnIndexOrThrow(NoteColumns.ID);
                int titleColumn = cursor.getColumnIndexOrThrow(
                        SearchManager.SUGGEST_COLUMN_TEXT_1);
                while (cursor.moveToNext() && ids.size() < 100) {
                    ids.add(cursor.getLong(idColumn));
                    titles.add(cursor.getString(titleColumn));
                }
            }
        } catch (RuntimeException e) {
            Log.e(TAG, "Search failed: " + e.getClass().getSimpleName());
            Toast.makeText(this, R.string.search_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        if (ids.isEmpty()) {
            Toast.makeText(this, R.string.search_no_results, Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle(R.string.menu_search)
                .setItems(titles.toArray(new String[0]), (dialog, which) -> {
                    Intent intent = new Intent(this, NoteEditActivity.class);
                    intent.setAction(Intent.ACTION_VIEW);
                    intent.putExtra(SearchManager.EXTRA_DATA_KEY, String.valueOf(ids.get(which)));
                    intent.putExtra(SearchManager.USER_QUERY, query);
                    startActivityForResult(intent, REQUEST_CODE_OPEN_NODE);
                }).show();
    }

    private void exportNoteToText() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TITLE, getString(R.string.file_name_txt_format,
                android.text.format.DateFormat.format(getString(R.string.format_date_ymd),
                        System.currentTimeMillis())));
        startActivityForResult(intent, REQUEST_CODE_EXPORT_TEXT);
    }

    private void exportNoteToText(final Uri destination) {
        new TextExportTask(this, destination).execute();
    }

    private static final class TextExportTask extends AsyncTask<Void, Void, Integer> {
        private final WeakReference<NotesListActivity> owner;
        private final BackupUtils backup;
        private final Uri destination;
        TextExportTask(NotesListActivity activity, Uri destination) {
            owner = new WeakReference<>(activity);
            backup = BackupUtils.getInstance(activity.getApplicationContext());
            this.destination = destination;
        }
        @Override protected Integer doInBackground(Void... unused) { return backup.exportToText(destination); }
        @Override protected void onPostExecute(Integer result) {
            NotesListActivity activity = owner.get();
            if (activity == null || activity.mDestroyed || activity.isFinishing()) { return; }
            new AlertDialog.Builder(activity)
                    .setTitle(result == BackupUtils.STATE_SUCCESS ? R.string.success_sdcard_export : R.string.failed_sdcard_export)
                    .setMessage(result == BackupUtils.STATE_SUCCESS ? R.string.exported_to_selected_file : R.string.error_sdcard_export)
                    .setPositiveButton(android.R.string.ok, null).show();
        }
    }

    private boolean isSyncMode() {
        return NotesPreferenceActivity.getSyncAccountName(this).trim().length() > 0;
    }

    private void startPreferenceActivity() {
        Activity from = getParent() != null ? getParent() : this;
        Intent intent = new Intent(from, NotesPreferenceActivity.class);
        from.startActivityIfNeeded(intent, -1);
    }

    private class OnListItemClickListener implements OnItemClickListener {

        public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
            if (isListBusy()) { return; }
            if (view instanceof NotesListItem) {
                NoteItemData item = ((NotesListItem) view).getItemData();
                if (mNotesListAdapter.isInChoiceMode()) {
                    position -= mNotesListView.getHeaderViewsCount();
                    mSelectionController.select(position, !mNotesListAdapter.isSelectedItem(position));
                    return;
                }

                if (item.getType() == Notes.TYPE_FOLDER || item.getType() == Notes.TYPE_SYSTEM) {
                    openFolder(item);
                } else if (item.getType() == Notes.TYPE_NOTE) {
                    openNode(item);
                }
            }
        }

    }

    private void startQueryDestinationFolders() {
        String selection = NoteColumns.TYPE + "=? AND " + NoteColumns.PARENT_ID + "<>? AND " + NoteColumns.ID + "<>? AND " + RecycleBin.ACTIVE;
        selection = (mState == ListEditState.NOTE_LIST) ? selection:
            "(" + selection + ") OR (" + NoteColumns.ID + "=" + Notes.ID_ROOT_FOLDER + ")";

        mBackgroundQueryHandler.startQuery(FOLDER_LIST_QUERY_TOKEN,
                mNotesListAdapter.getSelectedItemIds(),
                Notes.CONTENT_NOTE_URI,
                FoldersListAdapter.PROJECTION,
                selection,
                new String[] {
                        String.valueOf(Notes.TYPE_FOLDER),
                        String.valueOf(Notes.ID_TRASH_FOLER),
                        String.valueOf(mCurrentFolderId)
                },
                NoteColumns.MODIFIED_DATE + " DESC");
    }

    @Override
    public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
        if (isListBusy() || !(view instanceof NotesListItem)) { return false; }
        NoteItemData item = ((NotesListItem) view).getItemData();
        if (item == null || item.getId() <= 0
                || (item.getType() != Notes.TYPE_NOTE && item.getType() != Notes.TYPE_FOLDER)) { return false; }
        mSelectionController.select(position - mNotesListView.getHeaderViewsCount(), true);
        mNotesListView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        return true;
    }


}
