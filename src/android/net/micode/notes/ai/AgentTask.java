package net.micode.notes.ai;


import org.json.JSONArray;
import org.json.JSONObject;
import java.util.UUID;

/** State for one command and its confirmation/backtracking checkpoints. */
final class AgentTask {
    boolean mapPreviewed;
    boolean libraryScan;
    boolean writeConfirmed;
    JSONObject pendingResponse;
    boolean allowUpdates;
    boolean needsTarget, targetPrepared;
    String targetTitle = "", destinationTitle = "";
    AgentWriteTarget targetSelection;
    long destinationId, sourceId;
    String destinationMode = "ask";
    final String id = UUID.randomUUID().toString(), command, inputTitle, inputBody;
    JSONArray transcript = new JSONArray();
    int steps;
    boolean started;
    volatile boolean finished;
    volatile AgentQuestion waiting;
    volatile AgentTools.Proposal proposal;
    final java.util.concurrent.CopyOnWriteArrayList<Decision> decisions =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    AgentTask(String command, String title, String body) {
        this.command = command;
        inputTitle = title;
        inputBody = body;
    }

    static final class Decision {
        boolean allowUpdatesBefore;
        String destinationBefore;
        String pendingResponseBefore;
        AgentQuestion question;
        String transcript;
        int step;

        Decision(AgentQuestion q, String text, int step) {
            question = q;
            transcript = text;
            this.step = step;
        }
    }
}
