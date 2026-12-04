package net.micode.notes.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import net.micode.notes.R;
import net.micode.notes.data.Notes;
import net.micode.notes.ocr.OcrController;
import net.micode.notes.ocr.OcrDraft;
import net.micode.notes.tool.DataUtils;
import net.micode.notes.tool.SafeLog;
import net.micode.notes.ai.AiSessionStore;

/** Select an image, review locally recognized text, then open an unsaved editor draft. */
public class OcrImportActivity extends Activity implements OcrController.Listener {
    private static final int PICK_IMAGE = 1;
    private static final String SESSION = "ocr_session";
    private OcrController mController;
    private ImageView mPreview;
    private EditText mTitle, mBody;
    private Button mChoose, mRecognize, mCreate;
    private AlertDialog mDialog;
    private int mAppliedRevision = -1;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.ocr_import);
        ImageView background = (ImageView) findViewById(R.id.ocr_background);
        background.addOnLayoutChangeListener((view, left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom) -> alignBackground(background));
        mPreview = (ImageView) findViewById(R.id.ocr_preview);
        mTitle = (EditText) findViewById(R.id.ocr_title);
        mBody = (EditText) findViewById(R.id.ocr_text);
        mChoose = (Button) findViewById(R.id.ocr_choose);
        mRecognize = (Button) findViewById(R.id.ocr_recognize);
        mCreate = (Button) findViewById(R.id.ocr_create);
        sizeActionIcon(mChoose);
        sizeActionIcon(mRecognize);
        sizeActionIcon(mCreate);
        mTitle.setFilters(new InputFilter[] {new InputFilter.LengthFilter(OcrDraft.MAX_TITLE_LENGTH)});
        mBody.setFilters(new InputFilter[] {new InputFilter.LengthFilter(OcrDraft.MAX_TEXT_LENGTH)});
        if (state != null) {
            mTitle.setText(state.getString("ocr_title", ""));
            mBody.setText(state.getString("ocr_review", ""));
            mAppliedRevision = state.getInt("ocr_applied_revision", -1);
        }
        mController = (OcrController) getFragmentManager().findFragmentByTag(SESSION);
        if (mController == null) {
            mController = new OcrController();
            getFragmentManager().beginTransaction().add(mController, SESSION).commit();
            getFragmentManager().executePendingTransactions();
        }
        findViewById(R.id.ocr_back).setOnClickListener(view -> onBackPressed());
        mChoose.setOnClickListener(view -> confirmReplace(R.string.ocr_replace_image, this::chooseImage));
        mRecognize.setOnClickListener(view -> confirmReplace(R.string.ocr_replace_text, mController::recognize));
        mCreate.setOnClickListener(view -> createNote());
        findViewById(R.id.ocr_ai).setOnClickListener(view -> openAiAssistant());
        mBody.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { updateCreate(); }
            public void afterTextChanged(Editable text) { }
        });
        onOcrStateChanged();
    }

    @Override protected void onStart() {
        super.onStart();
        mController.setListener(this);
        onOcrStateChanged();
    }

    @Override protected void onStop() {
        mController.setListener(null);
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("ocr_title", mTitle.getText().toString());
        state.putString("ocr_review", mBody.getText().toString());
        state.putInt("ocr_applied_revision", mAppliedRevision);
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        if (mDialog != null) { mDialog.dismiss(); }
        mPreview.setImageDrawable(null);
        super.onDestroy();
    }

    @Override public void onOcrStateChanged() {
        if (isFinishing() || isDestroyed()) { return; }
        boolean busy = mController.isBusy();
        mPreview.setImageBitmap(mController.getImage());
        boolean hasImage = mController.getImage() != null;
        mPreview.setVisibility(hasImage ? View.VISIBLE : View.GONE);
        findViewById(R.id.ocr_image_placeholder).setVisibility(hasImage ? View.GONE : View.VISIBLE);
        findViewById(R.id.ocr_progress).setVisibility(busy ? View.VISIBLE : View.GONE);
        ((TextView) findViewById(R.id.ocr_status)).setText(mController.getStatus());
        mChoose.setEnabled(!busy);
        mRecognize.setEnabled(!busy && hasImage);
        mChoose.setAlpha(mChoose.isEnabled() ? 1f : 0.45f);
        mRecognize.setAlpha(mRecognize.isEnabled() ? 1f : 0.45f);
        mTitle.setEnabled(!busy);
        mBody.setEnabled(!busy);
        if (mController.getResult() != null && mAppliedRevision != mController.getRevision()) {
            if (mController.clearsTitle()) { mTitle.setText(""); }
            mBody.setText(mController.getResult());
            mAppliedRevision = mController.getRevision();
        }
        updateCreate();
    }

    private void updateCreate() {
        mCreate.setEnabled(!mController.isBusy() && mBody.getText().toString().trim().length() > 0);
        mCreate.setAlpha(mCreate.isEnabled() ? 1f : 0.55f);
    }

    /** Uniform scale-to-fill, centered horizontally and anchored to the bottom edge. */
    private static void alignBackground(ImageView view) {
        Drawable drawable = view.getDrawable();
        if (drawable == null || drawable.getIntrinsicWidth() <= 0 || drawable.getIntrinsicHeight() <= 0
                || view.getWidth() == 0 || view.getHeight() == 0) { return; }
        float scale = Math.max((float) view.getWidth() / drawable.getIntrinsicWidth(),
                (float) view.getHeight() / drawable.getIntrinsicHeight());
        Matrix matrix = new Matrix();
        matrix.setScale(scale, scale);
        matrix.postTranslate((view.getWidth() - drawable.getIntrinsicWidth() * scale) / 2f,
                view.getHeight() - drawable.getIntrinsicHeight() * scale);
        view.setImageMatrix(matrix);
    }

    /** The supplied PNGs have one resolution; size their compound drawables in dp. */
    private static void sizeActionIcon(Button view) {
        Drawable icon = view.getCompoundDrawablesRelative()[0];
        if (icon == null) { return; }
        int size = Math.round(24 * view.getResources().getDisplayMetrics().density);
        icon.setBounds(0, 0, size, size);
        view.setCompoundDrawablesRelative(icon, null, null, null);
    }

    private void confirmReplace(int message, Runnable action) {
        if (mController.isBusy()) { return; }
        if (mBody.getText().toString().trim().length() == 0
                && mTitle.getText().toString().trim().length() == 0) {
            action.run();
            return;
        }
        mDialog = new AlertDialog.Builder(this).setMessage(message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> action.run()).show();
    }

    private void chooseImage() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                .addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, PICK_IMAGE);
        } catch (ActivityNotFoundException failure) {
            Toast.makeText(this, R.string.ocr_picker_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_IMAGE && result == RESULT_OK && data != null && data.getData() != null) {
            mController.load(data.getData());
        }
    }

    private void createNote() {
        if (isFinishing() || mController.isBusy()) { return; }
        String text = mBody.getText().toString();
        if (text.trim().length() == 0) { return; }
        long folder = getIntent().getLongExtra(Notes.INTENT_EXTRA_FOLDER_ID, Notes.ID_ROOT_FOLDER);
        try {
            if (folder != Notes.ID_ROOT_FOLDER && (folder < 0 || !DataUtils.visibleInNoteDatabase(
                    getContentResolver(), folder, Notes.TYPE_FOLDER))) {
                folder = Notes.ID_ROOT_FOLDER;
            }
            Intent intent = OcrDraft.editorIntent(this, folder,
                    getIntent().getIntExtra(Notes.INTENT_EXTRA_TAGS, 0), mTitle.getText().toString(), text);
            startActivity(intent);
            finish();
        } catch (RuntimeException failure) {
            SafeLog.error("OcrImportActivity", "Open imported draft failed", failure);
            Toast.makeText(this, R.string.ocr_create_error, Toast.LENGTH_LONG).show();
        }
    }

    private void openAiAssistant() {
        String text=mBody.getText().toString();if(mController.isBusy()||text.trim().isEmpty()){return;}
        net.micode.notes.ai.AgentSession.get(this).attachInput(mTitle.getText().toString(),text);
        AgentUi.toggle(this);
    }

    private void openAiPreviewLegacy() {
        if (mController.isBusy() || mBody.getText().toString().trim().isEmpty()) {
            Toast.makeText(this, R.string.ai_input_invalid, Toast.LENGTH_LONG).show(); return;
        }
        AiSessionStore.Session source = new AiSessionStore.Session(mTitle.getText().toString(),
                mBody.getText().toString(), false, 0, -1,
                getIntent().getLongExtra(Notes.INTENT_EXTRA_FOLDER_ID, Notes.ID_ROOT_FOLDER),
                getIntent().getIntExtra(Notes.INTENT_EXTRA_TAGS, 0));
        startActivity(new Intent(this, AiPreviewActivity.class)
                .putExtra(AiSessionStore.EXTRA_SESSION, AiSessionStore.put(source)));
    }

    @Override public void onBackPressed() {
        if (mController.getImage() == null && !mController.isBusy()
                && mBody.getText().length() == 0 && mTitle.getText().length() == 0) {
            super.onBackPressed();
            return;
        }
        mDialog = new AlertDialog.Builder(this).setMessage(R.string.ocr_discard_confirm)
                .setNegativeButton(R.string.ocr_continue, null)
                .setPositiveButton(R.string.ocr_discard, (dialog, which) -> finish()).show();
    }
}
