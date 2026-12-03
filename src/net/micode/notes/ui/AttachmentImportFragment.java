package net.micode.notes.ui;

import android.app.Fragment;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Bundle;
import net.micode.notes.model.NoteAttachments;

/** Retains an in-flight document inspection across Activity recreation, without retaining its view. */
public final class AttachmentImportFragment extends Fragment {
    private boolean busy;
    private NoteAttachments.Entry pending;
    private boolean failed;
    private int generation;
    public void invalidate() { generation++; pending = null; failed = false; }
    @Override public void onCreate(Bundle state) { super.onCreate(state); setRetainInstance(true); }
    public boolean isBusy() { return busy; }
    public NoteAttachments.Entry takeResult() { NoteAttachments.Entry value = pending; pending = null; return value; }
    public boolean takeFailure() { boolean value = failed; failed = false; return value; }
    public void load(Uri uri) {
        if (busy) { return; }
        busy = true;
        final int requestGeneration = generation;
        new ImportTask(this, getActivity().getApplicationContext(), uri, requestGeneration)
                .executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }
    private static final class ImportTask extends AsyncTask<Void, Void, NoteAttachments.Entry> {
        private final java.lang.ref.WeakReference<AttachmentImportFragment> owner;
        private final android.app.Application application;
        private final Uri uri;
        private final int requestGeneration;
        ImportTask(AttachmentImportFragment fragment, Context context, Uri uri, int generation) {
            owner = new java.lang.ref.WeakReference<>(fragment);
            this.application = (android.app.Application) context.getApplicationContext(); this.uri = uri; this.requestGeneration = generation;
        }
            protected NoteAttachments.Entry doInBackground(Void... unused) {
                try {
                    application.getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    return NoteAttachments.inspect(application, uri);
                } catch (Exception error) { return null; }
            }
            protected void onPostExecute(NoteAttachments.Entry value) {
                AttachmentImportFragment fragment = owner.get();
                if (fragment == null) { return; }
                fragment.busy = false;
                if (requestGeneration != fragment.generation) { return; }
                fragment.pending = value; fragment.failed = value == null;
                if (fragment.getActivity() instanceof NoteEditActivity && fragment.isResumed()) {
                    ((NoteEditActivity) fragment.getActivity()).consumeAttachmentResult();
                }
            }
    }
}
