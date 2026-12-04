package net.micode.notes.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.database.Cursor;
import android.database.ContentObserver;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Handler;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import net.micode.notes.R;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.model.NoteTags;
import net.micode.notes.model.RecycleBin;
import net.micode.notes.tool.RecycleBinEffects;
import net.micode.notes.tool.SafeLog;
import net.micode.notes.tool.NotePreview;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Read-only deleted-note previews with explicit, batch-capable restore and purge actions. */
public class RecycleBinActivity extends Activity {
    private final ArrayList<RecycleBin.Item> mItems = new ArrayList<RecycleBin.Item>();
    private final Set<Long> mSelected = new HashSet<Long>();
    private final ItemAdapter mAdapter = new ItemAdapter();
    private TextView mHeading, mStatus;
    private Button mRestore, mDelete, mClear, mSelectAll, mBack;
    private View mProgress;
    private AlertDialog mDialog;
    private boolean mBusy, mDestroyed, mSelecting;
    private int mGeneration;
    private final Handler mHandler = new Handler();
    private final Runnable mReload = () -> {
        if (!mDestroyed && !mBusy) {
            loadItems();
        }
    };
    private final ContentObserver mObserver = new ContentObserver(mHandler) {
        @Override public void onChange(boolean selfChange) {
            mHandler.removeCallbacks(mReload);
            mHandler.postDelayed(mReload, 120);
        }
    };
    private static final int RESTORE = 1;
    private static final int PURGE = 2;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.recycle_bin);
        if (state != null) {
            long[] ids = state.getLongArray("recycle_selection");
            if (ids != null) {
                for (long id : ids) {
                    mSelected.add(id);
                }
            }
            mSelecting = state.getBoolean("recycle_selecting", !mSelected.isEmpty());
        }
        mHeading = (TextView) findViewById(R.id.recycle_heading);
        mStatus = (TextView) findViewById(R.id.recycle_status);
        mRestore = (Button) findViewById(R.id.recycle_restore);
        mDelete = (Button) findViewById(R.id.recycle_delete);
        mClear = (Button) findViewById(R.id.recycle_clear);
        mSelectAll = (Button) findViewById(R.id.recycle_select_all);
        mBack = (Button) findViewById(R.id.recycle_back);
        mProgress = findViewById(R.id.recycle_progress);
        ListView list = (ListView) findViewById(R.id.recycle_list);
        list.setAdapter(mAdapter);
        list.setEmptyView(findViewById(R.id.recycle_empty));
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (!mBusy) {
                if (mSelecting) {
                    toggleSelection(mItems.get(position).id);
                } else {
                    preview(mItems.get(position));
                }
            }
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            if (!mBusy) {
                mSelecting = true;
                toggleSelection(mItems.get(position).id);
            }
            return true;
        });
        mBack.setOnClickListener(view -> onBackPressed());
        mSelectAll.setOnClickListener(view -> {
            if (mSelected.size() == mItems.size()) {
                mSelected.clear();
            } else {
                for (RecycleBin.Item item : mItems) {
                    mSelected.add(item.id);
                }
            }
            mAdapter.notifyDataSetChanged();
            updateControls();
        });
        mRestore.setOnClickListener(view -> confirm(new HashSet<Long>(mSelected), RESTORE, false));
        mDelete.setOnClickListener(view -> confirm(new HashSet<Long>(mSelected), PURGE, false));
        mClear.setOnClickListener(view -> {
            Set<Long> ids = new HashSet<Long>();
            for (RecycleBin.Item item : mItems) {
                ids.add(item.id);
            }
            confirm(ids, PURGE, true);
        });
        updateControls();
    }

    @Override protected void onStart() {
        super.onStart();
        getContentResolver().registerContentObserver(Notes.CONTENT_NOTE_URI, true, mObserver);
        loadItems();
    }

    @Override protected void onStop() {
        getContentResolver().unregisterContentObserver(mObserver);
        mHandler.removeCallbacks(mReload);
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        long[] ids = new long[mSelected.size()];
        int index = 0;
        for (Long id : mSelected) {
            ids[index++] = id;
        }
        state.putLongArray("recycle_selection", ids);
        state.putBoolean("recycle_selecting", mSelecting);
    }

    @Override public void onBackPressed() {
        if (mBusy) {
            return;
        }
        if (mSelecting) {
            mSelecting = false;
            mSelected.clear();
            mAdapter.notifyDataSetChanged();
            updateControls();
        } else {
            super.onBackPressed();
        }
    }

    private void toggleSelection(long id) {
        if (!mSelected.remove(id)) {
            mSelected.add(id);
        }
        mAdapter.notifyDataSetChanged();
        updateControls();
    }

    @Override protected void onDestroy() {
        mDestroyed = true;
        ++mGeneration;
        if (mDialog != null) {
            mDialog.dismiss();
        }
        super.onDestroy();
    }

    private void loadItems() {
        new LoadTask(this, ++mGeneration).execute();
    }

    private String quantity(int resource, int count) {
        return getResources().getQuantityString(resource, count, count);
    }

    private void updateControls() {
        int actionsVisibility = mSelecting ? View.VISIBLE : View.GONE;
        findViewById(R.id.recycle_top_actions).setVisibility(actionsVisibility);
        findViewById(R.id.recycle_bottom_actions).setVisibility(actionsVisibility);
        mBack.setText(mSelecting ? android.R.string.cancel : R.string.recycle_back);
        mBack.setEnabled(!mBusy);
        mHeading.setText(quantity(R.plurals.recycle_heading_count, mItems.size()));
        mStatus.setText(mSelected.isEmpty() ? ""
                : quantity(R.plurals.recycle_selection_count, mSelected.size()));
        mStatus.setVisibility(mSelecting && !mSelected.isEmpty() ? View.VISIBLE : View.GONE);
        mRestore.setEnabled(!mBusy && !mSelected.isEmpty());
        mDelete.setEnabled(!mBusy && !mSelected.isEmpty());
        mClear.setEnabled(!mBusy && !mItems.isEmpty());
        mSelectAll.setEnabled(!mBusy && !mItems.isEmpty());
        mSelectAll.setText(!mItems.isEmpty() && mSelected.size() == mItems.size()
                ? R.string.recycle_select_none : R.string.recycle_select_all);
        mProgress.setVisibility(mBusy ? View.VISIBLE : View.GONE);
    }

    private void preview(RecycleBin.Item item) {
        String tags = NoteTags.display(this, item.tags);
        if (TextUtils.isEmpty(tags)) {
            tags = getString(R.string.recycle_no_tags);
        }
        String text = getString(R.string.recycle_details, location(item), tags, deletedAt(item));
        text += "\n\n" + (item.type == Notes.TYPE_FOLDER ? getString(R.string.recycle_folder_hint)
                : item.content);
        TextView body = new TextView(this);
        int padding = (int) (16 * getResources().getDisplayMetrics().density);
        body.setPadding(padding, padding, padding, padding);
        body.setTextSize(17);
        body.setTextIsSelectable(true);
        body.setText(text);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        Set<Long> one = new HashSet<Long>();
        one.add(item.id);
        mDialog = new AlertDialog.Builder(this).setTitle(title(item)).setView(scroll)
                .setPositiveButton(R.string.recycle_restore_one,
                        (dialog, which) -> confirm(one, RESTORE, false))
                .setNeutralButton(R.string.recycle_delete_one,
                        (dialog, which) -> confirm(one, PURGE, false))
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private String title(RecycleBin.Item item) {
        String title = item.type == Notes.TYPE_FOLDER ? item.content
                : NotePreview.title(item.title, item.content);
        if (title.length() == 0) {
            title = getString(R.string.recycle_untitled);
        }
        return item.type == Notes.TYPE_FOLDER ? getString(R.string.recycle_folder_title, title) : title;
    }

    private String location(RecycleBin.Item item) {
        if (item.originalParent == Notes.ID_ROOT_FOLDER) {
            return getString(R.string.recycle_root);
        }
        if (item.originalParent == Notes.ID_CALL_RECORD_FOLDER) {
            return getString(R.string.call_record_folder_name);
        }
        try (Cursor cursor = getContentResolver().query(Notes.CONTENT_NOTE_URI,
                new String[] {NoteColumns.SNIPPET}, NoteColumns.ID + "=?",
                new String[] {String.valueOf(item.originalParent)}, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getString(0);
            }
        } catch (RuntimeException error) {
            SafeLog.error("RecycleBinActivity", "Read original folder failed", error);
        }
        return getString(R.string.recycle_missing_folder);
    }

    private String deletedAt(RecycleBin.Item item) {
        return DateUtils.formatDateTime(this, item.deletedDate, DateUtils.FORMAT_SHOW_DATE
                | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_SHOW_YEAR);
    }

    private void confirm(Set<Long> ids, int action, boolean clear) {
        if (mBusy || ids.isEmpty()) {
            return;
        }
        int message = action == RESTORE ? R.plurals.recycle_restore_confirm
                : (clear ? R.plurals.recycle_clear_confirm : R.plurals.recycle_delete_confirm);
        mDialog = new AlertDialog.Builder(this)
                .setMessage(quantity(message, ids.size()))
                .setPositiveButton(action == RESTORE ? R.string.recycle_restore_one
                        : R.string.recycle_delete_one, (dialog, which) -> {
                    mBusy = true;
                    updateControls();
                    mAdapter.notifyDataSetChanged();
                    new ChangeTask(this, ids, action).execute();
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private final class ItemAdapter extends BaseAdapter {
        public int getCount() { return mItems.size(); }
        public RecycleBin.Item getItem(int position) { return mItems.get(position); }
        public long getItemId(int position) { return getItem(position).id; }
        public boolean hasStableIds() { return true; }

        public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView == null ? LayoutInflater.from(RecycleBinActivity.this)
                    .inflate(R.layout.recycle_bin_item, parent, false) : convertView;
            RecycleBin.Item item = getItem(position);
            ((TextView) row.findViewById(R.id.recycle_item_title)).setText(title(item));
            String tags = NoteTags.display(RecycleBinActivity.this, item.tags);
            ((TextView) row.findViewById(R.id.recycle_item_meta)).setText(
                    getString(R.string.recycle_item_info, deletedAt(item)));
            TextView labels = (TextView) row.findViewById(R.id.recycle_item_tags);
            labels.setText(tags);
            labels.setVisibility(TextUtils.isEmpty(tags) ? View.GONE : View.VISIBLE);
            CheckBox check = (CheckBox) row.findViewById(R.id.recycle_item_check);
            check.setContentDescription(getString(R.string.recycle_select_item, title(item)));
            check.setOnCheckedChangeListener(null);
            check.setChecked(mSelected.contains(item.id));
            check.setVisibility(mSelecting ? View.VISIBLE : View.GONE);
            check.setEnabled(mSelecting && !mBusy);
            check.setOnCheckedChangeListener((button, selected) -> {
                if (mBusy || !mSelecting) {
                    return;
                }
                if (selected) {
                    mSelected.add(item.id);
                } else {
                    mSelected.remove(item.id);
                }
                updateControls();
            });
            return row;
        }
    }

    private static final class LoadTask extends AsyncTask<Void, Void, List<RecycleBin.Item>> {
        private final WeakReference<RecycleBinActivity> mOwner;
        private final ContentResolver mResolver;
        private final int mGeneration;
        LoadTask(RecycleBinActivity owner, int generation) {
            mOwner = new WeakReference<RecycleBinActivity>(owner);
            mResolver = owner.getContentResolver();
            mGeneration = generation;
        }
        protected List<RecycleBin.Item> doInBackground(Void... unused) {
            try {
                return RecycleBin.list(mResolver);
            } catch (RuntimeException error) {
                SafeLog.error("RecycleBinActivity", "Load recycle list failed", error);
                return null;
            }
        }
        protected void onPostExecute(List<RecycleBin.Item> items) {
            RecycleBinActivity owner = mOwner.get();
            if (owner == null || owner.mDestroyed || owner.mGeneration != mGeneration) {
                return;
            }
            if (items == null) {
                Toast.makeText(owner, R.string.recycle_load_failed, Toast.LENGTH_SHORT).show();
                return;
            }
            owner.mItems.clear();
            owner.mItems.addAll(items);
            Set<Long> visible = new HashSet<Long>();
            for (RecycleBin.Item item : items) {
                visible.add(item.id);
            }
            owner.mSelected.retainAll(visible);
            if (items.isEmpty()) {
                owner.mSelecting = false;
            }
            owner.mAdapter.notifyDataSetChanged();
            owner.updateControls();
        }
    }

    private static final class ChangeTask extends AsyncTask<Void, Void, RecycleBin.Result> {
        private final WeakReference<RecycleBinActivity> mOwner;
        private final android.content.Context mContext;
        private final Set<Long> mIds;
        private final int mAction;
        private boolean mEffectsOk;
        ChangeTask(RecycleBinActivity owner, Set<Long> ids, int action) {
            mOwner = new WeakReference<RecycleBinActivity>(owner);
            mContext = owner.getApplicationContext();
            mIds = new HashSet<Long>(ids);
            mAction = action;
        }
        protected RecycleBin.Result doInBackground(Void... unused) {
            RecycleBin.Result result = mAction == RESTORE
                    ? RecycleBin.restore(mContext.getContentResolver(), mIds)
                    : RecycleBin.purge(mContext.getContentResolver(), mIds);
            mEffectsOk = !result.success || RecycleBinEffects.apply(mContext, result, mAction == RESTORE);
            return result;
        }
        protected void onPostExecute(RecycleBin.Result result) {
            RecycleBinActivity owner = mOwner.get();
            if (owner == null || owner.mDestroyed || owner.isFinishing()) {
                return;
            }
            owner.mBusy = false;
            Toast.makeText(owner, !result.success ? R.string.recycle_operation_failed
                    : (!mEffectsOk ? R.string.recycle_effect_failed : R.string.recycle_operation_done),
                    Toast.LENGTH_SHORT).show();
            if (result.success) {
                owner.mSelecting = false;
                owner.mSelected.clear();
                owner.setResult(RESULT_OK);
                owner.loadItems();
            }
            owner.updateControls();
            owner.mAdapter.notifyDataSetChanged();
        }
    }
}
