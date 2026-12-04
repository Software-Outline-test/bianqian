package net.micode.notes.ai;

import org.json.JSONException;
import org.json.JSONObject;
import java.util.UUID;

/** Immutable text-only request. Never includes contact, image or attachment data. */
public final class AiRequest {
    public static final int MAX_INPUT = 12000;
    public final String id = UUID.randomUUID().toString();
    public final String title, body, operation, format, locale, model;
    public final boolean checklist;

    public AiRequest(String title, String body, boolean checklist, String operation, String format, String locale) {
        this(title, body, checklist, operation, format, locale, null);
    }
    public AiRequest(String title, String body, boolean checklist, String operation, String format, String locale, String model) {
        if (title == null || title.length() > 120 || body == null || body.trim().isEmpty()
                || body.codePointCount(0, body.length()) > MAX_INPUT
                || !oneOf(operation, "organize", "summarize", "format_note", "extract_tasks")
                || !oneOf(format, "general", "course", "meeting", "steps")
                || !oneOf(locale, "zh-CN", "zh-TW", "en")
                || (model != null && !model.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,199}"))) {
            throw new IllegalArgumentException("Invalid AI input");
        }
        this.title = title; this.body = body; this.checklist = checklist;
        this.operation = operation; this.format = format; this.locale = locale;
        this.model = model;
    }

    private static boolean oneOf(String value, String... choices) {
        for (String choice : choices) { if (choice.equals(value)) { return true; } }
        return false;
    }

    public JSONObject json() throws JSONException {
        JSONObject source = new JSONObject().put("title", title).put("body", body)
                .put("mode", checklist ? "checklist" : "text");
        JSONObject request = new JSONObject().put("request_id", id).put("operation", operation)
                .put("format", format).put("locale", locale).put("source", source);
        if (model != null) { request.put("model", model); }
        return request;
    }
}
