package net.micode.notes.ocr;

import android.app.Fragment;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;

import net.micode.notes.R;
import net.micode.notes.tool.SafeLog;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Retained, headless session: callbacks never keep a stopped Activity alive. */
public class OcrController extends Fragment {
    public interface Listener { void onOcrStateChanged(); }
    private final ExecutorService mWorker = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private Context mContext;
    private Listener mListener;
    private Bitmap mImage;
    private File mFile;
    private volatile boolean mClosed;
    private boolean mBusy, mRecognizing, mClearTitle;
    private int mRevision;
    private int mStatus = R.string.ocr_choose_hint;
    private String mResult;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setRetainInstance(true);
        mContext = getActivity().getApplicationContext();
        if (state != null) {
            mRevision = state.getInt("ocr_revision");
            mFile = OcrImageLoader.restoredCacheFile(mContext, state.getString("ocr_image_path"));
            if (mFile != null) {
                mBusy = true;
                mStatus = R.string.ocr_loading;
                File file = mFile;
                mWorker.execute(() -> {
                    try {
                        Bitmap bitmap = OcrImageLoader.decode(file);
                        mMain.post(() -> deliverImage(file, bitmap, false));
                    } catch (IOException | RuntimeException | OutOfMemoryError failure) {
                        mMain.post(this::imageFailed);
                    }
                });
            }
        }
    }

    public void setListener(Listener listener) { mListener = listener; }
    public Bitmap getImage() { return mImage; }
    public boolean isBusy() { return mBusy; }
    public int getStatus() { return mStatus; }
    public String getResult() { return mResult; }
    public int getRevision() { return mRevision; }
    public boolean clearsTitle() { return mClearTitle; }

    public void load(Uri uri) {
        if (mClosed || mBusy) { return; }
        mBusy = true;
        mStatus = R.string.ocr_loading;
        notifyChanged();
        mWorker.execute(() -> {
            try {
                OcrImageLoader.Image image = OcrImageLoader.importImage(mContext, uri);
                mMain.post(() -> deliverImage(image.file, image.bitmap, true));
            } catch (IOException | RuntimeException | OutOfMemoryError failure) {
                mMain.post(this::imageFailed);
            }
        });
    }

    private void deliverImage(File file, Bitmap image, boolean newSelection) {
        mBusy = false;
        if (mClosed) {
            image.recycle();
            file.delete();
            return;
        }
        Bitmap previous = mImage;
        File previousFile = mFile;
        mImage = image;
        mFile = file;
        mStatus = R.string.ocr_ready;
        // Reloading the same image after recreation must preserve user edits.
        if (newSelection) {
            mResult = "";
            mClearTitle = true;
            mRevision++;
        }
        notifyChanged();
        if (previous != null && previous != image) { previous.recycle(); }
        if (previousFile != null && !previousFile.equals(file)) { previousFile.delete(); }
    }

    private void imageFailed() {
        mBusy = false;
        if (!mClosed) {
            mStatus = R.string.ocr_image_error;
            notifyChanged();
        }
    }

    public void recognize() {
        if (mClosed || mBusy || mImage == null) { return; }
        mBusy = true;
        mRecognizing = true;
        mStatus = R.string.ocr_recognizing;
        notifyChanged();
        final TextRecognizer recognizer;
        try {
            recognizer = TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
        } catch (RuntimeException failure) {
            SafeLog.error("OcrController", "Initialize OCR failed", failure);
            recognitionFinished(null);
            return;
        }
        try {
            recognizer.process(InputImage.fromBitmap(mImage, 0)).addOnCompleteListener(task -> {
                recognizer.close();
                if (!task.isSuccessful() && task.getException() != null) {
                    SafeLog.error("OcrController", "Recognize image failed", task.getException());
                }
                recognitionFinished(task.isSuccessful() ? task.getResult().getText() : null);
            });
        } catch (RuntimeException failure) {
            recognizer.close();
            SafeLog.error("OcrController", "Start OCR failed", failure);
            recognitionFinished(null);
        }
    }

    private void recognitionFinished(String text) {
        mBusy = false;
        mRecognizing = false;
        if (mClosed) {
            releaseImage();
            return;
        }
        if (text == null) {
            mStatus = R.string.ocr_recognition_error;
        } else if (text.trim().length() == 0) {
            mStatus = R.string.ocr_no_text;
        } else if (text.length() > OcrDraft.MAX_TEXT_LENGTH) {
            mStatus = R.string.ocr_text_too_long;
        } else {
            mResult = text.trim();
            mClearTitle = false;
            mRevision++;
            mStatus = R.string.ocr_done;
        }
        notifyChanged();
    }

    private void notifyChanged() {
        if (mListener != null) { mListener.onOcrStateChanged(); }
    }

    @Override public void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("ocr_revision", mRevision);
        if (mFile != null) { state.putString("ocr_image_path", mFile.getPath()); }
    }

    @Override public void onDetach() {
        mListener = null;
        super.onDetach();
    }

    @Override public void onDestroy() {
        mClosed = true;
        mListener = null;
        mWorker.shutdownNow();
        // ML Kit may still be reading the bitmap; its completion callback releases it.
        if (!mRecognizing) { releaseImage(); }
        if (mFile != null) { mFile.delete(); }
        super.onDestroy();
    }

    private void releaseImage() {
        if (mImage != null) {
            mImage.recycle();
            mImage = null;
        }
    }
}
