package net.micode.notes.ai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class AiResult {
    public static final class Task {
        public final String text, owner, due, quote;
        Task(String text, String owner, String due, String quote) {
            this.text = text; this.owner = owner; this.due = due; this.quote = quote;
        }
        public String display() {
            return text + (owner == null ? "" : " · " + owner) + (due == null ? "" : " · " + due);
        }
    }
    public final String title, body, summary;
    public final int tags;
    public final List<Task> tasks;
    public final List<String> warnings;
    AiResult(String title, String body, String summary, int tags, List<Task> tasks, List<String> warnings) {
        this.title = title; this.body = body; this.summary = summary; this.tags = tags;
        this.tasks = Collections.unmodifiableList(new ArrayList<>(tasks));
        this.warnings = Collections.unmodifiableList(new ArrayList<>(warnings));
    }
}
