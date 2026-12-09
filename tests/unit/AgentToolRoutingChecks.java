package net.micode.notes;

import net.micode.notes.ai.AgentToolPolicy;
import net.micode.notes.ai.AgentWritePolicy;
import org.json.JSONArray;
import org.json.JSONObject;

/** Runs with Android-compatible org.json on the host; never opens a database or calls a model. */
public final class AgentToolRoutingChecks {
    private static int checks;

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
        checks++;
    }

    private static JSONArray call(String name, JSONObject args) throws Exception {
        return new JSONArray().put(new JSONObject().put("id", "generated_call").put("type", "function")
                .put("function", new JSONObject().put("name", name).put("arguments", args.toString())));
    }

    private static JSONObject function(JSONArray calls) throws Exception {
        return calls.getJSONObject(0).getJSONObject("function");
    }

    private static JSONObject args(JSONArray calls) throws Exception {
        return new JSONObject(function(calls).getString("arguments"));
    }

    public static void main(String[] ignored) throws Exception {
        JSONArray calls = call("update_note", new JSONObject().put("id", 777).put("mode", "replace")
                .put("body", "生成结果"));
        AgentToolPolicy.routeTextWrites(calls, "new", 0);
        check(function(calls).getString("name").equals("create_note"), "Home save creates, never overwrites source");
        check(!args(calls).has("id") && !args(calls).has("mode"), "No existing target in new-note payload");
        check(args(calls).getString("body").equals("生成结果"), "Generated text is preserved");
        check(!args(calls).getString("title").isEmpty(), "New note has a title fallback");

        for (String mode : new String[] {"append", "replace"}) {
            calls = call("create_note", new JSONObject().put("title", "生成标题")
                    .put("body", "生成结果").put("source_ids", new JSONArray().put(99)));
            AgentToolPolicy.routeTextWrites(calls, mode, 12);
            check(function(calls).getString("name").equals("update_note"), "Existing destination updates");
            check(args(calls).getLong("id") == 12, "UI-selected target overrides source ID");
            check(args(calls).getString("mode").equals(mode), "User-selected append/replace is honored");
            check(!args(calls).has("title"), "Saving a body never silently renames the existing note");
            check(!args(calls).has("source_ids"), "Create-only arguments do not leak into update schema");
        }

        calls = call("update_note", new JSONObject().put("id", 999).put("mode", "replace")
                .put("body", "新内容").put("title", "误改标题"));
        AgentToolPolicy.routeTextWrites(calls, "append", 12);
        check(args(calls).getLong("id") == 12 && args(calls).getString("mode").equals("append"),
                "A model cannot override the confirmed target or append choice");

        calls = call("create_note", new JSONObject().put("title", "结果").put("body", "聊天结果")
                .put("source_ids", new JSONArray().put(999)));
        AgentToolPolicy.routeTextWrites(calls, "new", 0);
        check(args(calls).getJSONArray("source_ids").length() == 0, "Conversation source does not reuse historical note IDs");
        calls = call("create_note", new JSONObject().put("title", "结果").put("body", "原文摘要")
                .put("source_ids", new JSONArray().put(12)));
        AgentToolPolicy.routeTextWrites(calls, "new", 0);
        check(args(calls).getJSONArray("source_ids").length() == 0, "Source versions are derived by the native tool, not model IDs");

        calls = call("read_note", new JSONObject().put("id", 99));
        String before = calls.toString();
        AgentToolPolicy.routeTextWrites(calls, "new", 0);
        check(before.equals(calls.toString()), "Read-only tools are untouched");
        check(AgentWritePolicy.confirm("new", "apply").equals("new"), "Confirmation preserves home destination");
        String mixed = "待办安排：\n- [ ] 完成作业";
        calls = call("create_note", new JSONObject().put("title", "安排").put("body", mixed).put("checklist", true));
        AgentToolPolicy.routeTextWrites(calls, "new", 0);
        check(!args(calls).getBoolean("checklist"), "Mixed headings stay ordinary text notes");
        check(args(calls).getString("body").equals(mixed), "Mixed content is preserved without inventing tasks");
        String nativeList = "√ 已完成\n□ 待完成";
        calls = call("create_note", new JSONObject().put("title", "清单").put("body", nativeList).put("checklist", true));
        AgentToolPolicy.routeTextWrites(calls, "new", 0);
        check(args(calls).getBoolean("checklist"), "Valid native checklists stay interactive");
        check(args(calls).getString("body").equals(nativeList), "Checklist completion markers are unchanged");
        try {
            AgentToolPolicy.routeTextWrites(call("create_note", new JSONObject().put("title", "x").put("body", "y")),
                    "current", 12);
            throw new AssertionError("Unconfirmed destination must fail");
        } catch (IllegalArgumentException expected) { check(true, "Unconfirmed current choice cannot write"); }
        System.out.println("Tool routing checks passed: " + checks);
    }
}
