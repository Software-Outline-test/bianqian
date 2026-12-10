package net.micode.notes.ai;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONException;

/** Device-side tool permissions and conversion of legacy map writes into previews. */
public final class AgentToolPolicy {
    private AgentToolPolicy() {}

    public static void normalizeMapCalls(JSONArray calls) throws JSONException {
        for (int index = 0; index < calls.length(); index++) {
            JSONObject function = calls.getJSONObject(index).getJSONObject("function");
            String name = function.getString("name");
            JSONObject arguments = new JSONObject(function.getString("arguments"));
            if (arguments.has("nodes") && (name.equals("create_mind_map")
                    || name.equals("set_note_mind_map") || name.equals("update_note"))) {
                JSONArray sources = arguments.optJSONArray("source_ids");
                if (sources == null) sources = new JSONArray();
                if (arguments.optLong("id", 0) > 0) sources.put(arguments.getLong("id"));
                JSONObject preview = new JSONObject()
                        .put("title", arguments.optString("title", "思维导图"))
                        .put("nodes", arguments.getJSONArray("nodes"))
                        .put("source_ids", sources);
                function.put("name", "preview_mind_map").put("arguments", preview.toString());
            }
        }
    }

    public static boolean isReadOnlyTool(String name) {
        switch (name) {
            case "preview_mind_map":
            case "ask_user":
            case "search_notes":
            case "read_note":
            case "read_input":
            case "list_recycled":
            case "list_folders":
                return true;
            default:
                return false;
        }
    }

    /** Route generated text to the destination chosen by the UI, never to a model-supplied ID. */
    public static void routeTextWrites(JSONArray calls, String mode, long destinationId) throws JSONException {
        for (int i = 0; i < calls.length(); i++) {
            JSONObject function = calls.getJSONObject(i).getJSONObject("function");
            String name = function.getString("name");
            if (!name.equals("create_note") && !name.equals("update_note")) continue;
            JSONObject input = new JSONObject(function.getString("arguments"));
            String body = input.optString("body");
            JSONObject output = new JSONObject().put("body", body)
                    .put("checklist", input.optBoolean("checklist", false) && nativeChecklist(body));
            if (mode.equals("new")) {
                String title = input.optString("title", "").trim();
                if (title.isEmpty()) title = net.micode.notes.tool.NotePreview.title("", input.optString("body"));
                if (title.isEmpty()) title = "新便签";
                int end = Math.min(title.length(), 120);
                if (end > 0 && end < title.length() && Character.isHighSurrogate(title.charAt(end - 1))) end--;
                output.put("title", title.substring(0, end));
                // The native tool derives provenance from its own read snapshots after confirmation.
                output.put("source_ids", new JSONArray());
                function.put("name", "create_note");
            } else if (destinationId > 0 && (mode.equals("append") || mode.equals("replace"))) {
                output.put("id", destinationId).put("mode", mode);
                function.put("name", "update_note");
            } else {
                throw new IllegalArgumentException("No confirmed text destination");
            }
            function.put("arguments", output.toString());
        }
    }

    /** Mixed headings/Markdown stay plain text, preserving every character instead of rejecting a save. */
    private static boolean nativeChecklist(String body) {
        for (String line : body.split("\n", -1)) {
            if (!line.trim().isEmpty() && !line.startsWith("□ ") && !line.startsWith("√ ")) return false;
        }
        return true;
    }

    public static boolean containsWrite(JSONArray calls) throws org.json.JSONException {
        for (int index = 0; index < calls.length(); index++) {
            if (!isReadOnlyTool(calls.getJSONObject(index).getJSONObject("function").getString("name"))) {
                return true;
            }
        }
        return false;
    }

}
