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
import android.view.ActionMode;
import android.view.Display;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MenuItem.OnMenuItemClickListener;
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
import android.widget.PopupMenu;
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
    private PopupMenu mItemPopup;
    private AlertDialog mFolderDialog, mSortDialog;
    private final Handler mListHandler = new Handler();
    private final Runnable mReloadList = () -> {
        if (mStarted && !mDestroyed && !mRecycleBusy) { startAsyncNotesListQuery(); }
    };
    private final ContentObserver mListObserver = new ContentObserver(mListHandler) {
        @Override public void onChange(boolean selfChange) {
            mListHandler.removeCallbacks(mReloadList);
            mListHandler.postDelayed(mReloadList, 120);
        }
    };

    private ContentResolver mContentResolver;

    private ModeCallback mModeCallBack;

    private static final String TAG = "NotesListActivity";

    public static final int NOTES_LISTVIEW_SCROLL_RATE = 30;

    private NoteItemData mFocusNoteDataItem;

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
        net.micode.notes.ai.AiSettings.importLocalSetup(this);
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
        ((NotesListView) mNotesListView).setSecondaryClickListener(this::showItemActions);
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
        mModeCallBack = new ModeCallback();
    }

    private class ModeCallback implements ListView.MultiChoiceModeListener, OnMenuItemClickListener {
        private DropdownMenu mDropDownMenu;
        private ActionMode mActionMode;
        private MenuItem mMoveMenu;

        public boolean onCreateActionMode(ActionMode mode, Menu menu) {
            findViewById(R.id.more_options).setVisibility(View.GONE);
            getMenuInflater().inflate(R.menu.note_list_options, menu);
            menu.findItem(R.id.delete).setOnMenuItemClickListener(this);
            mMoveMenu = menu.findItem(R.id.move);
            if (mFocusNoteDataItem.getParentId() == Notes.ID_CALL_RECORD_FOLDER
                    || DataUtils.getUserFolderCount(mContentResolver) == 0) {
                mMoveMenu.setVisible(false);
            } else {
                mMoveMenu.setVisible(true);
                mMoveMenu.setOnMenuItemClickListener(this);
            }
            mActionMode = mode;
            mNotesListAdapter.setChoiceMode(true);
            mNotesListView.setLongClickable(false);
            mAddNewNote.setVisibility(View.GONE);

            View customView = LayoutInflater.from(NotesListActivity.this).inflate(
                    R.layout.note_list_dropdown_menu, null);
            mode.setCustomView(customView);
            mDropDownMenu = new DropdownMenu(NotesListActivity.this,
                    (Button) customView.findViewById(R.id.selection_menu),
                    R.menu.note_list_dropdown);
            mDropDownMenu.setOnDropdownMenuItemClickListener(new PopupMenu.OnMenuItemClickListener(){
                public boolean onMenuItemClick(MenuItem item) {
                    mNotesListAdapter.selectAll(!mNotesListAdapter.isAllSelected());
                    updateMenu();
                    return true;
                }

            });
            return true;
        }

        private void updateMenu() {
            int selectedCount = mNotesListAdapter.getSelectedCount();
            // Update dropdown menu
            String format = getResources().getString(R.string.menu_select_title, selectedCount);
            mDropDownMenu.setTitle(format);
            MenuItem item = mDropDownMenu.findItem(R.id.action_select_all);
            if (item != null) {
                if (mNotesListAdapter.isAllSelected()) {
                    item.setChecked(true);
                    item.setTitle(R.string.menu_deselect_all);
                } else {
                    item.setChecked(false);
                    item.setTitle(R.string.menu_select_all);
                }
            }
        }

        public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
            // TODO Auto-generated method stub
            return false;
        }

        public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
            // TODO Auto-generated method stub
            return false;
        }

        public void onDestroyActionMode(ActionMode mode) {
            mActionMode = null;
            mNotesListAdapter.setChoiceMode(false);
            mNotesListAdapter.notifyDataSetChanged();
            mNotesListView.setLongClickable(true);
            mAddNewNote.setVisibility(View.VISIBLE);
            findViewById(R.id.more_options).setVisibility(View.VISIBLE);
        }

        public void finishActionMode() {
            if (mActionMode != null) {
                mActionMode.finish();
            }
        }

        public void onItemCheckedStateChanged(ActionMode mode, int position, long id,
                boolean checked) {
            mNotesListAdapter.setCheckedItem(position, checked);
            updateMenu();
        }

        public boolean onMenuItemClick(MenuItem item) {
            if (mNotesListAdapter.getSelectedCount() == 0) {
                Toast.makeText(NotesListActivity.this, getString(R.string.menu_select_none),
                        Toast.LENGTH_SHORT).show();
                return true;
            }

            switch (item.getItemId()) {
                case R.id.delete:
                    AlertDialog.Builder builder = new AlertDialog.Builder(NotesListActivity.this);
                    builder.setTitle(getString(R.string.alert_title_delete));
                    builder.setIcon(android.R.drawable.ic_dialog_alert);
                    builder.setMessage(getString(R.string.alert_message_delete_notes,
                                             mNotesListAdapter.getSelectedCount()));
                    builder.setPositiveButton(android.R.string.ok,
                                             new DialogInterface.OnClickListener() {
                                                 public void onClick(DialogInterface dialog,
                                                         int which) {
                                                     batchDelete();
                                                 }
                                             });
                    builder.setNegativeButton(android.R.string.cancel, null);
                    builder.show();
                    break;
                case R.id.move:
                    startQueryDestinationFolders();
                    break;
                default:
                    return false;
            }
            return true;
        }
    }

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
        mModeCallBack.finishActionMode();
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
                    || token != FOLDER_LIST_QUERY_TOKEN || cursor == null || cursor.getCount() == 0) {
                if (cursor != null) { cursor.close(); }
                return;
            }
            activity.showFolderListMenu(cursor);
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
            if (owner == null || owner.mDestroyed || !owner.mStarted || owner.mRecycleBusy
                    || mGeneration != owner.mQueryGeneration) {
                if (cursor != null) { cursor.close(); }
                return;
            }
            if (cursor == null) {
                Toast.makeText(owner, R.string.note_list_load_failed, Toast.LENGTH_SHORT).show();
                return;
            }
            // Selection is positional in the legacy adapter; never carry it into a reordered cursor.
            owner.mModeCallBack.finishActionMode();
            owner.mNotesListAdapter.changeCursor(cursor);
        }
        protected void onCancelled(Cursor cursor) { if (cursor != null) { cursor.close(); } }
    }

    private void showItemActions(View row) {
        if (!(row instanceof NotesListItem) || mRecycleBusy || mDestroyed) { return; }
        NoteItemData data = ((NotesListItem) row).getItemData();
        if (data == null || data.getId() <= 0
                || (data.getType() != Notes.TYPE_NOTE && data.getType() != Notes.TYPE_FOLDER)) { return; }
        mModeCallBack.finishActionMode();
        if (mItemPopup != null) { mItemPopup.dismiss(); }
        PopupMenu popup = new PopupMenu(this, row);
        mItemPopup = popup;
        popup.getMenu().add(Menu.NONE, R.id.menu_pin_note, Menu.NONE,
                data.isPinned() ? R.string.menu_unpin_note : R.string.menu_pin_note);
        if (data.getType() == Notes.TYPE_FOLDER) {
            popup.getMenu().add(Menu.NONE, R.id.menu_rename_folder, Menu.NONE, R.string.menu_rename_folder);
            popup.getMenu().add(Menu.NONE, R.id.menu_delete_folder, Menu.NONE, R.string.menu_folder_delete);
        }
        popup.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.menu_pin_note) { changePinned(data); return true; }
            if (item.getItemId() == R.id.menu_rename_folder) {
                mFocusNoteDataItem = data;
                showCreateOrModifyFolderDialog(false);
                return true;
            }
            if (item.getItemId() == R.id.menu_delete_folder) {
                mFolderDialog = new AlertDialog.Builder(this).setTitle(R.string.alert_title_delete)
                        .setMessage(R.string.alert_message_delete_folder)
                        .setPositiveButton(android.R.string.ok, (dialog, which) -> deleteFolder(data.getId()))
                        .setNegativeButton(android.R.string.cancel, null).show();
                return true;
            }
            return false;
        });
        popup.setOnDismissListener(menu -> { if (mItemPopup == menu) { mItemPopup = null; } });
        popup.show();
    }

    private void changePinned(NoteItemData data) {
        if (!NoteOrdering.setPinned(mContentResolver, data.getId(), data.isPinned(), !data.isPinned())) {
            Toast.makeText(this, R.string.pin_state_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        startAsyncNotesListQuery();
    }

    private void showSortDialog() {
        mSortDialog = new AlertDialog.Builder(this).setTitle(R.string.menu_sort_notes)
                .setSingleChoiceItems(R.array.note_sort_modes, mSortMode, (dialog, which) -> {
                    if (!NoteOrdering.save(this, which)) {
                        Toast.makeText(this, R.string.sort_preference_failed, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    mSortMode = which;
                    mModeCallBack.finishActionMode();
                    startAsyncNotesListQuery();
                    dialog.dismiss();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void showFolderListMenu(Cursor cursor) {
        AlertDialog.Builder builder = new AlertDialog.Builder(NotesListActivity.this);
        builder.setTitle(R.string.menu_title_select_folder);
        final FoldersListAdapter adapter = new FoldersListAdapter(this, cursor);
        builder.setAdapter(adapter, new DialogInterface.OnClickListener() {

            public void onClick(DialogInterface dialog, int which) {
                if (!DataUtils.batchMoveToFolder(mContentResolver,
                        mNotesListAdapter.getSelectedItemIds(), adapter.getItemId(which))) {
                    Toast.makeText(NotesListActivity.this, R.string.note_move_failed,
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                Toast.makeText(
                        NotesListActivity.this,
                        getString(R.string.format_move_notes_to_folder,
                                mNotesListAdapter.getSelectedCount(),
                                adapter.getFolderName(NotesListActivity.this, which)),
                        Toast.LENGTH_SHORT).show();
                mModeCallBack.finishActionMode();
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

    private void batchDelete() {
        recycleItems(mNotesListAdapter.getSelectedItemIds(), true);
    }

    private void deleteFolder(long folderId) {
        HashSet<Long> ids = new HashSet<Long>();
        ids.add(folderId);
        recycleItems(ids, false);
    }

    private void recycleItems(HashSet<Long> ids, boolean finishSelection) {
        if (mRecycleBusy) {
            return;
        }
        mRecycleBusy = true;
        new RecycleTask(this, ids, finishSelection).execute();
    }

    @Override
    protected void onDestroy() {
        mDestroyed = true;
        mBackgroundQueryHandler.cancelOperation(FOLDER_LIST_QUERY_TOKEN);
        if (mListQueryTask != null) { mListQueryTask.cancel(false); }
        if (mItemPopup != null) { mItemPopup.dismiss(); }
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
        private final boolean mFinishSelection;
        private boolean mEffectsOk;

        RecycleTask(NotesListActivity owner, HashSet<Long> ids, boolean finishSelection) {
            mOwner = new WeakReference<NotesListActivity>(owner);
            mContext = owner.getApplicationContext();
            mResolver = owner.mContentResolver;
            mIds = new HashSet<Long>(ids);
            mFinishSelection = finishSelection;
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
                Toast.makeText(owner, R.string.note_delete_failed, Toast.LENGTH_SHORT).show();
                return;
            }
            if (!mEffectsOk) {
                Toast.makeText(owner, R.string.recycle_effect_failed, Toast.LENGTH_SHORT).show();
            }
            if (mFinishSelection) {
                owner.mModeCallBack.finishActionMode();
            }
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
        final NoteItemData target = create ? null : mFocusNoteDataItem;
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
        menu.add(Menu.NONE, R.id.menu_ai_agent, Menu.NONE, R.string.agent_title);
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
        if (item.getItemId() == R.id.menu_ai_agent) { AgentUi.toggle(this); return true; }
        if (item.getItemId() == R.id.menu_sort_notes) {
            showSortDialog();
            return true;
        }
        if (item.getItemId() == R.id.menu_ocr_import) {
            AgentUi.openImages(this);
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
            if (view instanceof NotesListItem) {
                NoteItemData item = ((NotesListItem) view).getItemData();
                if (mNotesListAdapter.isInChoiceMode()) {
                    if (item.getType() == Notes.TYPE_NOTE) {
                        position = position - mNotesListView.getHeaderViewsCount();
                        mModeCallBack.onItemCheckedStateChanged(null, position, id,
                                !mNotesListAdapter.isSelectedItem(position));
                    }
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
                null,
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

    public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
        if (view instanceof NotesListItem) {
            mFocusNoteDataItem = ((NotesListItem) view).getItemData();
            if (mFocusNoteDataItem.getType() == Notes.TYPE_NOTE && !mNotesListAdapter.isInChoiceMode()) {
                if (mNotesListView.startActionMode(mModeCallBack) != null) {
                    mModeCallBack.onItemCheckedStateChanged(null, position, id, true);
                    mNotesListView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    return true;
                } else {
                    Log.e(TAG, "startActionMode fails");
                }
            } else if (mFocusNoteDataItem.getType() == Notes.TYPE_FOLDER) {
                // Folder actions belong to the secondary mouse button, never a long press.
                return true;
            }
        }
        return false;
    }
}
