package net.micode.notes.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Handler;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import net.micode.notes.R;
import net.micode.notes.data.Notes;
import net.micode.notes.data.Notes.NoteColumns;
import net.micode.notes.model.NoteTags;
import net.micode.notes.model.RecycleBin;
import net.micode.notes.tool.NotePreview;
import net.micode.notes.tool.RecycleBinEffects;
import net.micode.notes.tool.SafeLog;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Deleted-note cards expose direct restore and explicitly confirmed permanent deletion. */
public class RecycleBinActivity extends Activity {
    private static final int RESTORE = 1;
    private static final int PURGE = 2;
    // Also guards a replacement Activity while a mutation finishes during recreation.
    private static final AtomicBoolean CHANGE_RUNNING = new AtomicBoolean();
    private final ArrayList<RecycleBin.Item> mItems = new ArrayList<RecycleBin.Item>();
    private final ItemAdapter mAdapter = new ItemAdapter();
    private View mBack, mProgress, mEmpty, mLoadError;
    private ListView mList;
    private AlertDialog mDialog;
    private boolean mBusy, mLoading = true, mLoadFailed, mStarted, mDestroyed;
    private int mGeneration;
    private LoadTask mLoadTask;
    private final Handler mHandler = new Handler();
    private final Runnable mReload = new Runnable() {
        @Override public void run() {
            if (!mStarted || mDestroyed) { return; }
            if (isBusy()) { mHandler.postDelayed(this, 120); }
            else { loadItems(); }
        }
    };
    private final ContentObserver mObserver = new ContentObserver(mHandler) {
        @Override public void onChange(boolean selfChange) {
            mHandler.removeCallbacks(mReload);
            mHandler.postDelayed(mReload, 120);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.recycle_bin);
        mBack = findViewById(R.id.recycle_back);
        mProgress = findViewById(R.id.recycle_progress);
        mEmpty = findViewById(R.id.recycle_empty);
        mLoadError = findViewById(R.id.recycle_load_error);
        mList = (ListView) findViewById(R.id.recycle_list);
        mList.setAdapter(mAdapter);
        mList.setItemsCanFocus(true);
        mList.setLongClickable(false);
        mBack.setOnClickListener(view -> onBackPressed());
        mLoadError.setOnClickListener(view -> loadItems());
        updateControls();
    }

    @Override protected void onStart() {
        super.onStart();
        mStarted = true;
        getContentResolver().registerContentObserver(Notes.CONTENT_NOTE_URI, true, mObserver);
        if (isBusy()) { mHandler.post(mReload); }
        else { loadItems(); }
    }

    @Override protected void onStop() {
        mStarted = false;
        getContentResolver().unregisterContentObserver(mObserver);
        mHandler.removeCallbacks(mReload);
        ++mGeneration;
        if (mLoadTask != null) { mLoadTask.cancel(false); }
        super.onStop();
    }

    @Override public void onBackPressed() {
        if (!isBusy()) { super.onBackPressed(); }
    }

    @Override protected void onDestroy() {
        mDestroyed = true;
        ++mGeneration;
        if (mDialog != null) { dismissDialog(mDialog); }
        super.onDestroy();
    }

    private boolean isBusy() { return mBusy || CHANGE_RUNNING.get(); }
    private boolean canAct() { return mStarted && !mDestroyed && !mLoading && !mLoadFailed && !isBusy(); }

    private void loadItems() {
        if (!mStarted || mDestroyed || isBusy()) { return; }
        mHandler.removeCallbacks(mReload);
        if (mLoadTask != null) { mLoadTask.cancel(false); }
        mLoading = true;
        mLoadFailed = false;
        updateControls();
        mLoadTask = new LoadTask(this, ++mGeneration);
        mLoadTask.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void updateControls() {
        mBack.setEnabled(!isBusy());
        mProgress.setVisibility(mLoading || isBusy() ? View.VISIBLE : View.GONE);
        mList.setVisibility(mItems.isEmpty() ? View.GONE : View.VISIBLE);
        mEmpty.setVisibility(mItems.isEmpty() && !mLoading && !mLoadFailed && !isBusy()
                ? View.VISIBLE : View.GONE);
        mLoadError.setVisibility(mLoadFailed ? View.VISIBLE : View.GONE);
        mLoadError.setEnabled(!isBusy());
        mAdapter.notifyDataSetChanged();
    }

    private String title(RecycleBin.Item item) {
        String text = item.type == Notes.TYPE_FOLDER ? item.content : NotePreview.title(item.title, item.content);
        if (TextUtils.isEmpty(text)) { text = getString(R.string.recycle_untitled); }
        return item.type == Notes.TYPE_FOLDER ? getString(R.string.recycle_folder_title, text) : text;
    }

    private String deletedAt(RecycleBin.Item item) {
        return DateUtils.formatDateTime(this, item.deletedDate,
                DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME);
    }

    private String location(RecycleBin.Item item) {
        if (item.originalParent == Notes.ID_ROOT_FOLDER) { return getString(R.string.recycle_root); }
        if (item.originalParent == Notes.ID_CALL_RECORD_FOLDER) { return getString(R.string.call_record_folder_name); }
        try (Cursor cursor = getContentResolver().query(Notes.CONTENT_NOTE_URI,
                new String[] {NoteColumns.SNIPPET}, NoteColumns.ID + "=?",
                new String[] {String.valueOf(item.originalParent)}, null)) {
            if (cursor != null && cursor.moveToFirst()) { return cursor.getString(0); }
        } catch (RuntimeException error) {
            SafeLog.error("RecycleBinActivity", "Read original folder failed", error);
        }
        return getString(R.string.recycle_missing_folder);
    }

    private void preview(RecycleBin.Item item) {
        if (!canAct() || hasOpenDialog()) { return; }
        String tags = NoteTags.display(this, item.tags);
        if (TextUtils.isEmpty(tags)) { tags = getString(R.string.recycle_no_tags); }
        String text = getString(R.string.recycle_details, location(item), tags, deletedAt(item));
        text += "\n\n" + (item.type == Notes.TYPE_FOLDER ? getString(R.string.recycle_folder_hint)
                : (TextUtils.isEmpty(item.content) ? getString(R.string.recycle_no_content) : item.content));
        TextView body = new TextView(this);
        int padding = dp(20);
        body.setPadding(padding, padding, padding, padding);
        body.setTextSize(16);
        body.setTextColor(0xff513f31);
        body.setTextIsSelectable(true);
        body.setText(text);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title(item)).setView(scroll)
                .setNegativeButton(android.R.string.ok, null).create();
        trackDialog(dialog);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(view -> dismissDialog(dialog));
    }

    private void confirmDelete(RecycleBin.Item item) {
        if (!canAct() || hasOpenDialog()) { return; }
        View content = LayoutInflater.from(this).inflate(R.layout.recycle_bin_confirm,
                (ViewGroup) findViewById(android.R.id.content), false);
        boolean folder = item.type == Notes.TYPE_FOLDER;
        ((TextView) content.findViewById(R.id.recycle_confirm_title)).setText(folder
                ? R.string.recycle_delete_folder_title : R.string.recycle_delete_note_title);
        ((TextView) content.findViewById(R.id.recycle_confirm_message)).setText(getString(folder
                ? R.string.recycle_delete_folder_named : R.string.recycle_delete_note_named,
                NotePreview.excerpt(title(item), 80)));
        AlertDialog dialog = new AlertDialog.Builder(this).setView(content).create();
        content.findViewById(R.id.recycle_confirm_cancel).setOnClickListener(view -> dismissDialog(dialog));
        content.findViewById(R.id.recycle_confirm_delete).setOnClickListener(view -> {
            dismissDialog(dialog);
            change(item, PURGE);
        });
        trackDialog(dialog);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(.4f);
            window.setLayout(Math.min(getResources().getDisplayMetrics().widthPixels - dp(32), dp(420)),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    private void trackDialog(AlertDialog dialog) {
        mDialog = dialog;
        dialog.setOnDismissListener(ignored -> { if (mDialog == dialog) { mDialog = null; } });
    }

    private boolean hasOpenDialog() { return mDialog != null && mDialog.isShowing(); }

    private void dismissDialog(AlertDialog dialog) {
        // OnDismiss is dispatched asynchronously; release the guard before submitting a confirmed action.
        if (mDialog == dialog) { mDialog = null; }
        dialog.dismiss();
    }

    private void change(RecycleBin.Item target, int action) {
        if (!canAct() || hasOpenDialog()) { return; }
        boolean current = false;
        for (RecycleBin.Item item : mItems) {
            if (item.id == target.id && item.version == target.version && item.deletedDate == target.deletedDate) {
                current = true;
                break;
            }
        }
        if (!current) {
            Toast.makeText(this, R.string.recycle_item_changed, Toast.LENGTH_SHORT).show();
            loadItems();
            return;
        }
        if (!CHANGE_RUNNING.compareAndSet(false, true)) { return; }
        mBusy = true;
        ++mGeneration;
        if (mLoadTask != null) { mLoadTask.cancel(false); }
        updateControls();
        try { new ChangeTask(this, target.id, action).execute(); }
        catch (RuntimeException error) {
            CHANGE_RUNNING.set(false);
            mBusy = false;
            SafeLog.error("RecycleBinActivity", "Start recycle operation failed", error);
            Toast.makeText(this, R.string.recycle_operation_failed, Toast.LENGTH_SHORT).show();
            updateControls();
        }
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private final class ItemAdapter extends BaseAdapter {
        public int getCount() { return mItems.size(); }
        public RecycleBin.Item getItem(int position) { return mItems.get(position); }
        public long getItemId(int position) { return getItem(position).id; }
        public boolean hasStableIds() { return true; }

        public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                row = LayoutInflater.from(RecycleBinActivity.this).inflate(R.layout.recycle_bin_item, parent, false);
                row.setTag(new CardHolder(row));
            }
            CardHolder holder = (CardHolder) row.getTag();
            RecycleBin.Item item = getItem(position);
            String displayTitle = title(item);
            holder.title.setText(displayTitle);
            String excerpt = item.type == Notes.TYPE_FOLDER ? getString(R.string.recycle_folder_hint)
                    : NotePreview.excerpt(item.content, 120);
            holder.excerpt.setText(TextUtils.isEmpty(excerpt) ? getString(R.string.recycle_no_content) : excerpt);
            holder.meta.setText(getString(R.string.recycle_item_info, deletedAt(item)));
            String tags = NoteTags.display(RecycleBinActivity.this, item.tags);
            holder.tags.setText(tags);
            holder.tags.setVisibility(TextUtils.isEmpty(tags) ? View.GONE : View.VISIBLE);
            holder.restore.setContentDescription(getString(R.string.recycle_restore_item, displayTitle));
            holder.delete.setContentDescription(getString(R.string.recycle_delete_item, displayTitle));
            holder.restore.setEnabled(canAct());
            holder.delete.setEnabled(canAct());
            holder.restore.setAlpha(canAct() ? 1f : .45f);
            holder.delete.setAlpha(canAct() ? 1f : .45f);
            holder.card.setOnClickListener(view -> preview(item));
            holder.restore.setOnClickListener(view -> change(item, RESTORE));
            holder.delete.setOnClickListener(view -> confirmDelete(item));
            return row;
        }
    }

    private final class CardHolder {
        final View card;
        final TextView title, excerpt, meta, tags;
        final Button restore, delete;
        CardHolder(View row) {
            card = row.findViewById(R.id.recycle_card);
            title = (TextView) row.findViewById(R.id.recycle_item_title);
            excerpt = (TextView) row.findViewById(R.id.recycle_item_excerpt);
            meta = (TextView) row.findViewById(R.id.recycle_item_meta);
            tags = (TextView) row.findViewById(R.id.recycle_item_tags);
            restore = (Button) row.findViewById(R.id.recycle_item_restore);
            delete = (Button) row.findViewById(R.id.recycle_item_delete);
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
            try { return RecycleBin.list(mResolver); }
            catch (RuntimeException error) {
                SafeLog.error("RecycleBinActivity", "Load recycle list failed", error);
                return null;
            }
        }
        protected void onPostExecute(List<RecycleBin.Item> items) {
            RecycleBinActivity owner = mOwner.get();
            if (owner == null || owner.mDestroyed || !owner.mStarted || owner.isBusy()
                    || owner.mGeneration != mGeneration) { return; }
            owner.mLoading = false;
            owner.mLoadFailed = items == null;
            if (items != null) {
                owner.mItems.clear();
                owner.mItems.addAll(items);
            }
            owner.updateControls();
        }
    }

    private static final class ChangeTask extends AsyncTask<Void, Void, RecycleBin.Result> {
        private final WeakReference<RecycleBinActivity> mOwner;
        private final android.content.Context mContext;
        private final long mId;
        private final int mAction;
        private boolean mEffectsOk;
        ChangeTask(RecycleBinActivity owner, long id, int action) {
            mOwner = new WeakReference<RecycleBinActivity>(owner);
            mContext = owner.getApplicationContext();
            mId = id;
            mAction = action;
        }
        protected RecycleBin.Result doInBackground(Void... unused) {
            try {
                RecycleBin.Result result = mAction == RESTORE
                        ? RecycleBin.restore(mContext.getContentResolver(), Collections.singleton(mId))
                        : RecycleBin.purge(mContext.getContentResolver(), Collections.singleton(mId));
                mEffectsOk = !result.success || RecycleBinEffects.apply(mContext, result, mAction == RESTORE);
                return result;
            } finally {
                CHANGE_RUNNING.set(false);
                try { mContext.getContentResolver().notifyChange(Notes.CONTENT_NOTE_URI, null); }
                catch (RuntimeException error) {
                    SafeLog.error("RecycleBinActivity", "Notify recycle change failed", error);
                }
            }
        }
        protected void onPostExecute(RecycleBin.Result result) {
            RecycleBinActivity owner = mOwner.get();
            if (owner == null || owner.mDestroyed || owner.isFinishing()) { return; }
            owner.mBusy = false;
            if (result.success) { owner.setResult(RESULT_OK); }
            if (owner.mStarted) {
                Toast.makeText(owner, !result.success ? R.string.recycle_operation_failed
                        : (!mEffectsOk ? R.string.recycle_effect_failed : R.string.recycle_operation_done),
                        Toast.LENGTH_SHORT).show();
                owner.loadItems();
            } else { owner.updateControls(); }
        }
    }
}
