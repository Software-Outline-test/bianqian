package net.micode.notes.ai;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/** Fail closed before showing any model output as an applicable result. */
public final class AiResultValidator {
    private static final String[] TAGS = {"STUDY", "WORK", "LIFE", "MEETING", "TODO", "IDEA", "REFERENCE", "IMPORTANT"};
    private AiResultValidator() { }

    public static AiResult parse(String json, AiRequest request) throws JSONException {
        JSONObject root = new JSONObject(json);
        keys(root, "request_id", "schema_version", "title", "body", "summary", "suggested_tags", "tasks", "warnings");
        if (!request.id.equals(string(root, "request_id", 64))
                || !(root.get("schema_version") instanceof Integer) || root.getInt("schema_version") != 1) {
            throw new JSONException("Mismatched result");
        }
        String title = string(root, "title", 120), body = string(root, "body", 60000);
        String summary = string(root, "summary", 12000);
        JSONArray tags = root.getJSONArray("suggested_tags"); int mask = 0;
        if (tags.length() > 8) { throw new JSONException("Too many tags"); }
        for (int i = 0; i < tags.length(); i++) {
            Object tag = tags.get(i); int bit = 0;
            for (int j = 0; j < TAGS.length; j++) { if (TAGS[j].equals(tag)) { bit = 1 << j; } }
            if (bit == 0 || (mask & bit) != 0) { throw new JSONException("Invalid tag"); }
            mask |= bit;
        }
        ArrayList<AiResult.Task> tasks = new ArrayList<>();
        JSONArray entries = root.getJSONArray("tasks");
        if (entries.length() > 30) { throw new JSONException("Too many tasks"); }
        for (int i = 0; i < entries.length(); i++) {
            JSONObject item = entries.getJSONObject(i);
            keys(item, "text", "owner", "due_text", "source_quote");
            String text = string(item, "text", 2000), quote = string(item, "source_quote", 8000);
            String owner = nullable(item, "owner"), due = nullable(item, "due_text");
            if (text.trim().isEmpty() || quote.trim().isEmpty() || !request.body.contains(quote)
                    || (owner != null && (owner.trim().isEmpty() || !quote.contains(owner)))
                    || (due != null && (due.trim().isEmpty() || !quote.contains(due)))) {
                throw new JSONException("Ungrounded task");
            }
            tasks.add(new AiResult.Task(text, owner, due, quote));
        }
        ArrayList<String> warnings = new ArrayList<>(); JSONArray warningArray = root.getJSONArray("warnings");
        if (warningArray.length() > 10) { throw new JSONException("Too many warnings"); }
        for (int i = 0; i < warningArray.length(); i++) {
            Object warning = warningArray.get(i);
            if (!(warning instanceof String) || ((String) warning).length() > 2000) { throw new JSONException("Invalid warning"); }
            warnings.add((String) warning);
        }
        boolean extracting = "extract_tasks".equals(request.operation);
        if ((!extracting && !tasks.isEmpty()) || (extracting && !body.isEmpty())
                || ("summarize".equals(request.operation) && summary.trim().isEmpty())
                || (("organize".equals(request.operation) || "format_note".equals(request.operation)) && body.trim().isEmpty())) {
            throw new JSONException("Missing output");
        }
        return new AiResult(title, body, summary, mask, tasks, warnings);
    }

    private static String nullable(JSONObject object, String name) throws JSONException {
        return object.get(name) == JSONObject.NULL ? null : string(object, name, 240);
    }
    private static String string(JSONObject object, String name, int max) throws JSONException {
        Object value = object.get(name);
        if (!(value instanceof String) || ((String) value).length() > max) { throw new JSONException("Invalid string"); }
        return (String) value;
    }
    private static void keys(JSONObject object, String... names) throws JSONException {
        Set<String> expected = new HashSet<>(); java.util.Collections.addAll(expected, names);
        Iterator<String> keys = object.keys();
        while (keys.hasNext()) { if (!expected.remove(keys.next())) { throw new JSONException("Unknown field"); } }
        if (!expected.isEmpty()) { throw new JSONException("Missing field"); }
    }
}
