package net.micode.notes.ai;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;

/** Validated single/multiple-choice question and the user's answer payload. */
public final class AgentQuestion {
    public final String callId, text;
    public final boolean multiple;
    public final java.util.List<Option> options;

    public AgentQuestion(String callId, JSONObject args) throws Exception {
        this.callId = callId;
        text = args.getString("question");
        multiple = args.optBoolean("multiple", false);
        JSONArray data = args.getJSONArray("options");
        if (text.trim().isEmpty()
                || text.length() > 300
                || data.length() < 2
                || data.length() > 5) {
            throw new IllegalArgumentException("Invalid question");
        }
        ArrayList<Option> out = new ArrayList<>();
        java.util.HashSet<String> ids = new java.util.HashSet<>();
        for (int i = 0; i < data.length(); i++) {
            Option option = new Option(data.getJSONObject(i));
            if (!ids.add(option.id)) {
                throw new IllegalArgumentException("Duplicate choice");
            }
            out.add(option);
        }
        options = java.util.Collections.unmodifiableList(out);
    }

    public JSONObject answer(java.util.Set<String> selected, String extra) throws Exception {
        if (selected.isEmpty() && extra.trim().isEmpty()
                || !multiple && selected.size() > 1
                || extra.length() > 2000) {
            throw new IllegalArgumentException("Select options");
        }
        JSONArray values = new JSONArray();
        for (String id : selected) {
            Option found = null;
            for (Option option : options) {
                if (option.id.equals(id)) {
                    found = option;
                }
            }
            if (found == null) {
                throw new IllegalArgumentException("Stale option");
            }
            values.put(new JSONObject().put("id", id).put("label", found.label));
        }
        return new JSONObject()
                .put("success", true)
                .put("selected", values)
                .put("additional_text", extra);
    }

    public static final class Option {
        public final String id, label, description;

        Option(JSONObject json) throws Exception {
            id = json.getString("id");
            label = json.getString("label");
            description = json.optString("description", "");
            if (!id.matches("[A-Za-z0-9_-]{1,32}")
                    || label.trim().isEmpty()
                    || label.length() > 60
                    || description.length() > 150) {
                throw new IllegalArgumentException("Invalid option");
            }
        }
    }
}
