package net.micode.notes.ai;

import android.app.Fragment;
import android.os.Bundle;

/** Session-only undo survives view recreation, never a process restart. */
public final class AiEditState extends Fragment {
    public String pendingToken;
    public AiSessionStore.Session undoBefore, undoAfter;
    public long undoVersion;
    @Override public void onCreate(Bundle state) { super.onCreate(state); setRetainInstance(true); }
    public void clearUndo() { undoBefore = null; undoAfter = null; }
    public void reset() {
        if (pendingToken != null) { AiSessionStore.remove(pendingToken); }
        pendingToken = null; clearUndo();
    }
    @Override public void onDestroy() { reset(); super.onDestroy(); }
}
