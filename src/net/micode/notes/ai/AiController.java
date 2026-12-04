package net.micode.notes.ai;

import android.app.Fragment;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import net.micode.notes.R;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Retains only data and application context across view recreation. */
public class AiController extends Fragment {
    public interface Listener { void onAiChanged(); }
    public enum State { IDLE, REQUESTING, PREVIEW, ERROR, CANCELLED, APPLIED }
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Context context;
    private Listener listener;
    private AiClient active;
    private Future<?> future;
    private AiClient modelsClient;
    private Future<?> modelsFuture;
    private int modelsGeneration;
    private int generation;
    private boolean closed;
    public State state = State.IDLE;
    public AiResult result;
    public AiRequest request;
    public int error = R.string.ai_failed;
    public String inputTitle, inputBody, draftTitle, draftBody;
    public boolean useTitle = true, useBody = true;
    public boolean[] tagChoices, taskChoices;
    public String[] taskEdits;
    public int operationIndex, formatIndex;
    public AiModels models;
    public String selectedModel;
    public boolean modelsLoading;
    public int modelsError;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved); setRetainInstance(true); context = getActivity().getApplicationContext();
    }
    public void setListener(Listener listener) { this.listener = listener; }
    private void changed() { if (listener != null) { listener.onAiChanged(); } }
    public void generate(AiRequest input) {
        if (closed || state == State.REQUESTING || modelsLoading) { return; }
        int current = ++generation; request = input; result = null; draftTitle = null; draftBody = null;
        taskChoices = null; taskEdits = null; tagChoices = null; useTitle = true; useBody = true;
        state = State.REQUESTING; changed();
        AiClient client = createClient(); active = client;
        future = worker.submit(() -> {
            try {
                String token = AiSettings.token(context), endpoint = AiSettings.url(context);
                AiResult output = client.transform(endpoint, token, input);
                main.post(() -> {
                    if (closed || current != generation) { return; }
                    if (!AiSettings.enabled(context)) { cancel(); return; }
                    result = output; state = State.PREVIEW; changed();
                });
            } catch (Exception failure) {
                int message = R.string.ai_failed;
                if (failure instanceof AiClient.Failure) {
                    int status = ((AiClient.Failure) failure).status;
                    if (status == 401 || status == 403) { message = R.string.ai_unauthorized; }
                    else if (status == 429) { message = R.string.ai_limit; }
                    else if (status == 504) { message = R.string.ai_timeout; }
                }
                final int resource = message;
                main.post(() -> {
                    if (closed || current != generation) { return; }
                    state = State.ERROR; error = resource; changed();
                });
            }
        });
    }
    protected AiClient createClient() { return new AiClient(); }
    public void refreshModels() {
        if (closed || modelsLoading || state == State.REQUESTING) { return; }
        if (!AiSettings.enabled(context)) { models = null; selectedModel = null; modelsError = R.string.ai_not_configured; changed(); return; }
        int current = ++modelsGeneration;
        models = null; selectedModel = AiSettings.model(context); modelsLoading = true; modelsError = 0; changed();
        AiClient client = createClient(); modelsClient = client;
        modelsFuture = worker.submit(() -> {
            try {
                AiModels available = client.listModels(AiSettings.url(context), AiSettings.token(context));
                main.post(() -> {
                    if (closed || current != modelsGeneration) { return; }
                    modelsLoading = false;
                    if (!AiSettings.enabled(context)) { models = null; selectedModel = null; changed(); return; }
                    models = available;
                    int index = available.indexOf(selectedModel);
                    selectedModel = index < 0 ? null : available.models.get(index).id;
                    if (index < 0) { modelsError = R.string.ai_models_empty; }
                    changed();
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (closed || current != modelsGeneration) { return; }
                    modelsLoading = false; modelsError = R.string.ai_models_failed; models = null; selectedModel = null; changed();
                });
            }
        });
    }
    public void cancel() {
        generation++;
        modelsGeneration++;
        if (active != null) { active.cancel(); active = null; }
        if (future != null) { future.cancel(true); future = null; }
        if (modelsClient != null) { modelsClient.cancel(); modelsClient = null; }
        if (modelsFuture != null) { modelsFuture.cancel(true); modelsFuture = null; }
        modelsLoading = false;
        state = State.CANCELLED; changed();
    }
    @Override public void onDetach() { listener = null; super.onDetach(); }
    @Override public void onDestroy() {
        listener = null; closed = true; cancel(); worker.shutdownNow(); main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
