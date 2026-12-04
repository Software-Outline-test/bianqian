package net.micode.notes.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputFilter;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.AdapterView;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import net.micode.notes.R;
import net.micode.notes.ai.*;
import net.micode.notes.model.NoteTags;
import java.util.ArrayList;

/** All model output stays in this screen until explicitly accepted. */
public class AiPreviewActivity extends Activity implements AiController.Listener {
    private AiController controller;
    private AiSessionStore.Session source;
    private EditText inputTitle, inputBody, resultTitle, resultBody;
    private CheckBox useTitle, useBody;
    private Spinner operation, format, model;
    private AiModels renderedModels;
    private final ArrayList<CheckBox> tags = new ArrayList<>(), tasks = new ArrayList<>();
    private final ArrayList<EditText> taskEdits = new ArrayList<>();
    private AiResult rendered;
    private AlertDialog dialog;
    private boolean handedOff;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        source = AiSessionStore.get(getIntent().getStringExtra(AiSessionStore.EXTRA_SESSION));
        if (source == null) { toast(R.string.ai_expired); finish(); return; }
        setContentView(R.layout.ai_preview);
        controller = (AiController) getFragmentManager().findFragmentByTag("ai_controller");
        if (controller == null) {
            controller = new AiController();
            getFragmentManager().beginTransaction().add(controller, "ai_controller").commit();
            getFragmentManager().executePendingTransactions();
        }
        inputTitle = (EditText) findViewById(R.id.ai_source_title); inputBody = (EditText) findViewById(R.id.ai_source_body);
        resultTitle = (EditText) findViewById(R.id.ai_result_title); resultBody = (EditText) findViewById(R.id.ai_result_body);
        resultTitle.setFilters(new InputFilter[] {new InputFilter.LengthFilter(120)});
        useTitle = (CheckBox) findViewById(R.id.ai_use_title); useBody = (CheckBox) findViewById(R.id.ai_use_body);
        operation = (Spinner) findViewById(R.id.ai_operation); format = (Spinner) findViewById(R.id.ai_format);
        model = (Spinner) findViewById(R.id.ai_model);
        model.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onNothingSelected(AdapterView<?> parent) { }
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (controller.models == null || position < 0 || position >= controller.models.models.size()) { return; }
                AiModels.Model choice = controller.models.models.get(position);
                controller.selectedModel = choice.selectable ? choice.id : null;
                if (choice.selectable) { AiSettings.selectModel(AiPreviewActivity.this, choice.id); }
            }
        });
        ArrayAdapter<CharSequence> operations = ArrayAdapter.createFromResource(this, R.array.ai_operations, android.R.layout.simple_spinner_item);
        operations.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item); operation.setAdapter(operations);
        ArrayAdapter<CharSequence> formats = ArrayAdapter.createFromResource(this, R.array.ai_formats, android.R.layout.simple_spinner_item);
        formats.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item); format.setAdapter(formats);
        inputTitle.setText(controller.inputTitle == null ? source.title : controller.inputTitle);
        inputBody.setText(controller.inputBody == null ? source.body : controller.inputBody);
        operation.setSelection(controller.operationIndex); format.setSelection(controller.formatIndex);
        findViewById(R.id.ai_settings).setOnClickListener(view -> showSettings());
        findViewById(R.id.ai_refresh_models).setOnClickListener(view -> controller.refreshModels());
        findViewById(R.id.ai_generate).setOnClickListener(view -> confirmGenerate());
        findViewById(R.id.ai_cancel).setOnClickListener(view -> controller.cancel());
        findViewById(R.id.ai_discard).setOnClickListener(view -> onBackPressed());
        findViewById(R.id.ai_new_note).setOnClickListener(view -> accept("new"));
        findViewById(R.id.ai_append).setOnClickListener(view -> accept("append"));
        findViewById(R.id.ai_replace).setOnClickListener(view -> {
            if (source.checklist && useBody.isChecked()) { toast(R.string.ai_checklist_new); return; }
            dialog = new AlertDialog.Builder(this).setMessage(R.string.ai_replace_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok, (d, which) -> accept("replace")).show();
        });
        // OCR input can only be turned into a new note; it has no editable saved-note identity.
        if (source.noteId <= 0) {
            findViewById(R.id.ai_append).setVisibility(View.GONE); findViewById(R.id.ai_replace).setVisibility(View.GONE);
        }
        onAiChanged();
    }

    @Override protected void onStart() {
        super.onStart();
        if (controller != null) {
            controller.setListener(this); onAiChanged();
            if (AiSettings.enabled(this) && controller.models == null && !controller.modelsLoading
                    && controller.modelsError == 0 && controller.state != AiController.State.REQUESTING) { controller.refreshModels(); }
        }
    }
    @Override protected void onStop() {
        if (controller != null) { capture(); controller.setListener(null); }
        super.onStop();
    }
    private void capture() {
        if (inputBody == null) { return; }
        controller.inputTitle = inputTitle.getText().toString(); controller.inputBody = inputBody.getText().toString();
        controller.operationIndex = operation.getSelectedItemPosition(); controller.formatIndex = format.getSelectedItemPosition();
        if (rendered != null) {
            controller.draftTitle = resultTitle.getText().toString(); controller.draftBody = resultBody.getText().toString();
            controller.useTitle = useTitle.isChecked(); controller.useBody = useBody.isChecked();
            controller.tagChoices = new boolean[tags.size()];
            for (int i = 0; i < tags.size(); i++) { controller.tagChoices[i] = tags.get(i).isChecked(); }
            controller.taskChoices = new boolean[tasks.size()]; controller.taskEdits = new String[tasks.size()];
            for (int i = 0; i < tasks.size(); i++) {
                controller.taskChoices[i] = tasks.get(i).isChecked(); controller.taskEdits[i] = taskEdits.get(i).getText().toString();
            }
        }
    }
    private void confirmGenerate() {
        if (!AiSettings.enabled(this)) { toast(R.string.ai_not_configured); showSettings(); return; }
        if (controller.modelsLoading || controller.models == null || controller.selectedModel == null) {
            toast(R.string.ai_select_model); return;
        }
        try {
            AiRequest request = new AiRequest(inputTitle.getText().toString(), inputBody.getText().toString(), source.checklist,
                    AiFormat.OPERATIONS[operation.getSelectedItemPosition()], AiFormat.FORMATS[format.getSelectedItemPosition()],
                    AiFormat.locale(getResources().getConfiguration().locale), controller.selectedModel);
            dialog = new AlertDialog.Builder(this).setMessage(R.string.ai_confirm_send)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok, (d, which) -> { capture(); rendered = null; controller.generate(request); }).show();
        } catch (IllegalArgumentException error) { toast(R.string.ai_input_invalid); }
    }
    @Override public void onAiChanged() {
        if (isFinishing() || isDestroyed() || inputBody == null) { return; }
        boolean busy = controller.state == AiController.State.REQUESTING;
        inputTitle.setEnabled(!busy); inputBody.setEnabled(!busy); operation.setEnabled(!busy); format.setEnabled(!busy);
        if (controller.models != renderedModels) { renderModels(); }
        model.setEnabled(!busy && !controller.modelsLoading && controller.models != null);
        findViewById(R.id.ai_refresh_models).setEnabled(!busy && !controller.modelsLoading && AiSettings.enabled(this));
        findViewById(R.id.ai_generate).setEnabled(!busy && !controller.modelsLoading && controller.selectedModel != null);
        findViewById(R.id.ai_settings).setEnabled(!busy && !controller.modelsLoading);
        findViewById(R.id.ai_progress).setVisibility(busy || controller.modelsLoading ? View.VISIBLE : View.GONE);
        findViewById(R.id.ai_cancel).setVisibility(busy || controller.modelsLoading ? View.VISIBLE : View.GONE);
        int modelStatus = controller.modelsLoading ? R.string.ai_models_loading : controller.modelsError != 0
                ? controller.modelsError : controller.models == null ? R.string.ai_select_model : R.string.ai_models_hint;
        ((TextView) findViewById(R.id.ai_models_status)).setText(modelStatus);
        boolean preview = controller.state == AiController.State.PREVIEW && controller.result != null;
        findViewById(R.id.ai_output).setVisibility(preview ? View.VISIBLE : View.GONE);
        int status = busy ? R.string.ai_generating : preview ? R.string.ai_ready
                : controller.state == AiController.State.ERROR ? controller.error
                : controller.state == AiController.State.CANCELLED ? R.string.ai_cancelled : R.string.ai_scope;
        ((TextView) findViewById(R.id.ai_status)).setText(status);
        if (preview && rendered != controller.result) { render(); }
    }
    private void showSettings() { AiSettings.show(this, () -> controller.refreshModels()); }
    private void renderModels() {
        renderedModels = controller.models;
        ArrayList<String> names = new ArrayList<>();
        if (renderedModels != null) {
            for (AiModels.Model item : renderedModels.models) {
                names.add(item.toString() + (item.selectable ? "" : " · " + getString(R.string.ai_model_not_text)));
            }
        }
        final AiModels catalog = renderedModels;
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, names) {
            @Override public boolean areAllItemsEnabled() { return false; }
            @Override public boolean isEnabled(int position) { return catalog != null && catalog.models.get(position).selectable; }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item); model.setAdapter(adapter);
        if (catalog != null) {
            int selected = catalog.indexOf(controller.selectedModel);
            controller.selectedModel = selected < 0 ? null : catalog.models.get(selected).id;
            model.setSelection(selected);
        }
    }
    private void render() {
        rendered = controller.result;
        resultTitle.setText(controller.draftTitle == null ? rendered.title : controller.draftTitle);
        resultBody.setText(controller.draftBody == null
                ? ("summarize".equals(controller.request.operation) ? rendered.summary : rendered.body) : controller.draftBody);
        useTitle.setChecked(controller.useTitle); useBody.setChecked(controller.useBody);
        boolean extracting = "extract_tasks".equals(controller.request.operation);
        resultBody.setVisibility(extracting ? View.GONE : View.VISIBLE);
        LinearLayout tagLayout = (LinearLayout) findViewById(R.id.ai_tags); tagLayout.removeAllViews(); tags.clear();
        String[] names = NoteTags.names(this);
        for (int i = 0; i < names.length; i++) {
            CheckBox choice = new CheckBox(this); choice.setText(names[i]); choice.setSaveEnabled(false);
            choice.setChecked(controller.tagChoices == null ? (rendered.tags & (1 << i)) != 0 : controller.tagChoices[i]);
            tagLayout.addView(choice); tags.add(choice);
        }
        LinearLayout taskLayout = (LinearLayout) findViewById(R.id.ai_tasks); taskLayout.removeAllViews(); tasks.clear(); taskEdits.clear();
        for (int i = 0; i < rendered.tasks.size(); i++) {
            AiResult.Task task = rendered.tasks.get(i);
            CheckBox choice = new CheckBox(this); choice.setText(task.text); choice.setSaveEnabled(false);
            choice.setChecked(controller.taskChoices == null || controller.taskChoices[i]); taskLayout.addView(choice); tasks.add(choice);
            EditText edit = new EditText(this); edit.setSaveEnabled(false);
            edit.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            edit.setText(controller.taskEdits == null ? task.display() : controller.taskEdits[i]); taskLayout.addView(edit); taskEdits.add(edit);
            TextView quote = new TextView(this); quote.setText(getString(R.string.ai_task_quote, task.quote)); taskLayout.addView(quote);
        }
        String warnings = android.text.TextUtils.join("\n", rendered.warnings);
        if (extracting && tasks.isEmpty()) { warnings = getString(R.string.ai_no_tasks) + "\n" + warnings; }
        ((TextView) findViewById(R.id.ai_warnings)).setText(warnings);
    }
    private void accept(String action) {
        if (controller.state != AiController.State.PREVIEW || !AiSettings.enabled(this)) { toast(R.string.ai_not_configured); return; }
        if (AiSessionStore.get(source.token) != source) { toast(R.string.ai_expired); return; }
        try {
            String body = resultBody.getText().toString();
            boolean checklist = "extract_tasks".equals(controller.request.operation);
            if (checklist) {
                StringBuilder text = new StringBuilder();
                for (int i = 0; i < tasks.size(); i++) {
                    if (!tasks.get(i).isChecked()) { continue; }
                    String task = taskEdits.get(i).getText().toString().trim();
                    if (task.isEmpty()) { throw new IllegalArgumentException("Empty task"); }
                    text.append("□ ").append(task).append('\n');
                }
                body = text.toString();
            }
            int mask = 0;
            for (int i = 0; i < tags.size(); i++) { if (tags.get(i).isChecked()) { mask |= 1 << i; } }
            source.selection = new AiSessionStore.Selection(resultTitle.getText().toString(), body,
                    useTitle.isChecked(), useBody.isChecked(), checklist, mask);
            if ("new".equals(action)) {
                startActivity(AiDraft.editorIntent(this, source)); AiSessionStore.remove(source.token);
            } else {
                handedOff = true;
                setResult(RESULT_OK, new Intent().putExtra(AiSessionStore.EXTRA_SESSION, source.token)
                        .putExtra(AiSessionStore.EXTRA_ACTION, action));
            }
            controller.state = AiController.State.APPLIED; finish();
        } catch (RuntimeException error) { toast(R.string.ai_selection_invalid); }
    }
    @Override public void onBackPressed() {
        if (controller != null) { controller.cancel(); }
        if (source != null) { AiSessionStore.remove(source.token); }
        finish();
    }
    @Override protected void onDestroy() {
        if (dialog != null) { dialog.dismiss(); }
        if (isFinishing() && source != null && !handedOff) { AiSessionStore.remove(source.token); }
        super.onDestroy();
    }
    private void toast(int resource) { Toast.makeText(this, resource, Toast.LENGTH_LONG).show(); }
}
