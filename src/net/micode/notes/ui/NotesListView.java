package net.micode.notes.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ListView;

/** Consumes secondary-button gestures before ListView can treat them as ordinary item taps. */
public class NotesListView extends ListView {
    public interface SecondaryClickListener { void onSecondaryClick(View row); }
    private SecondaryClickListener mListener;
    private boolean mSecondaryActive, mSecondaryHandled;

    public NotesListView(Context context, AttributeSet attrs) { super(context, attrs); }
    public void setSecondaryClickListener(SecondaryClickListener listener) { mListener = listener; }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mSecondaryActive = (event.getButtonState() & MotionEvent.BUTTON_SECONDARY) != 0;
                mSecondaryHandled = false;
                if (mSecondaryActive) { return true; }
                break;
            case MotionEvent.ACTION_MOVE:
                if (mSecondaryActive) { return true; }
                break;
            case MotionEvent.ACTION_UP:
                if (mSecondaryActive) { dispatchSecondary(event); return true; }
                break;
            case MotionEvent.ACTION_CANCEL:
                if (mSecondaryActive) { mSecondaryActive = false; return true; }
                break;
            default: break;
        }
        return super.dispatchTouchEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        int action = event.getActionMasked();
        boolean secondary = (event.getActionButton() & MotionEvent.BUTTON_SECONDARY) != 0
                || (event.getButtonState() & MotionEvent.BUTTON_SECONDARY) != 0;
        if (action == MotionEvent.ACTION_BUTTON_PRESS && secondary) {
            if (!mSecondaryActive || mSecondaryHandled) { mSecondaryHandled = false; }
            mSecondaryActive = true;
            return true;
        }
        if (action == MotionEvent.ACTION_BUTTON_RELEASE && (secondary || mSecondaryActive)) {
            dispatchSecondary(event);
            return true;
        }
        return super.dispatchGenericMotionEvent(event);
    }

    private void dispatchSecondary(MotionEvent event) {
        if (mSecondaryHandled) { return; }
        mSecondaryHandled = true;
        int position = pointToPosition((int) event.getX(), (int) event.getY());
        if (position == INVALID_POSITION || mListener == null) { return; }
        View row = getChildAt(position - getFirstVisiblePosition());
        if (row != null) { mListener.onSecondaryClick(row); }
    }
}
