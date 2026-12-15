package net.micode.notes.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Read-only map/reduce over the whole library. No growing tool transcript or write capability. */
public final class AgentLibraryScan {
    public static final int BATCH_CHARS = 4500, SUMMARY_CHARS = 3000;
    private static final int CHUNK_CHARS = 2800, OVERLAP = 120;

    public interface Source extends AutoCloseable {
        Note next() throws Exception;
        int total();
        @Override void close();
    }

    public interface Analyzer {
        String analyze(String mode, String data) throws Exception;
    }

    public interface Progress {
        void update(int scanned, int total, boolean merging);
    }

    public interface Cancellation {
        boolean cancelled();
    }

    public static final class Note {
        public final long id;
        public final String title, body, created, modified;

        public Note(long id, String title, String body, String created, String modified) {
            this.id = id;
            this.title = title == null ? "" : title;
            this.body = body == null ? "" : body;
            this.created = created;
            this.modified = modified;
        }
    }

    public static final class Result {
        public final String text;
        public final int notes;

        Result(String text, int notes) {
            this.text = text;
            this.notes = notes;
        }
    }

    /** Match an explicit whole-library request, not the current editor or an implicit scope. */
    public static boolean requested(String command) {
        if (command == null) return false;
        String text = command.toLowerCase(Locale.ROOT);
        if (text.matches("(?s).*(不要|不需要|无需|無需|别|別|do not|don't).{0,24}"
                + "(所有|全部|全库|全庫|遍历|遍歷|all|every).*")) return false;
        if (text.matches("(?s).*(这个|這個|当前|當前|指定|《[^》]+》).{0,6}(文件夹|文件夾|便签夹|便簽夾).*"))
            return false;
        return text.matches("(?s).*(所有|全部|全库|全庫|每一[张篇条個个]?|遍历|遍歷)"
                + "(的|我|我的|已保存的|未删除的|未刪除的|有效的|所有|全部|一下|\\s){0,4}"
                + "(便签|便簽|笔记|筆記)(?!夹|夾).*")
                || text.matches("(?s).*(便签|便簽|笔记|筆記).{0,8}(全部|全都).*")
                || text.matches("(?s).*\\b(all|every)\\s+(my\\s+)?notes\\b.*");
    }

    private final Analyzer analyzer;
    private final Cancellation cancelled;
    private final Progress progress;
    // Binary reduction keeps only O(log batches) bounded summaries in memory.
    private final List<String> levels = new ArrayList<>();
    private int scanned, total;

    public AgentLibraryScan(Analyzer analyzer, Cancellation cancelled, Progress progress) {
        this.analyzer = analyzer;
        this.cancelled = cancelled;
        this.progress = progress;
    }

    public Result run(Source source) throws Exception {
        levels.clear();
        scanned = 0;
        total = source.total();
        StringBuilder batch = new StringBuilder();
        progress.update(0, total, false);
        Note note;
        while (true) {
            checkCancelled();
            note = source.next();
            if (note == null) break;
            int offset = 0;
            do {
                checkCancelled();
                int end = boundary(note.body, Math.min(note.body.length(), offset + CHUNK_CHARS));
                String part = "\n[便签 #" + note.id + "；标题：" + clip(note.title, 512)
                        + "；创建时间：" + note.created + "；修改时间：" + note.modified
                        + "；正文位置：" + offset + "-" + end + "/" + note.body.length()
                        + "]\n" + note.body.substring(offset, end) + "\n[本段结束]\n";
                if (batch.length() + part.length() > BATCH_CHARS) {
                    flush(batch);
                }
                batch.append(part);
                if (end == note.body.length()) break;
                // Overlap chunks so a task and its deadline can be read together across a split.
                offset = boundary(note.body, end - OVERLAP);
            } while (true);
            scanned++;
            progress.update(scanned, total, false);
        }
        flush(batch);
        if (scanned != total) throw new IllegalStateException("Library changed while scanning");
        if (scanned == 0) return new Result("", 0);
        String merged = null;
        for (String summary : levels) {
            if (summary != null) {
                merged = merged == null ? summary : analyze("merge", summary + "\n\n" + merged);
            }
        }
        String reply = analyze("final", merged);
        return new Result(reply, scanned);
    }

    private void flush(StringBuilder batch) throws Exception {
        if (batch.length() == 0) return;
        String summary = analyze("extract", batch.toString());
        batch.setLength(0);
        int level = 0;
        while (level < levels.size() && levels.get(level) != null) {
            summary = analyze("merge", levels.get(level) + "\n\n" + summary);
            levels.set(level++, null);
        }
        if (level == levels.size()) levels.add(summary);
        else levels.set(level, summary);
    }

    private String analyze(String mode, String data) throws Exception {
        checkCancelled();
        progress.update(scanned, total, !"extract".equals(mode));
        String result = analyzer.analyze(mode, data);
        checkCancelled();
        if (result == null || result.trim().isEmpty() || result.length() > SUMMARY_CHARS) {
            throw new IllegalStateException("Invalid library summary");
        }
        return result;
    }

    private void checkCancelled() throws InterruptedException {
        if (cancelled.cancelled() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Library scan cancelled");
        }
    }

    private static String clip(String text, int length) {
        return text.substring(0, boundary(text, Math.min(text.length(), length)));
    }

    private static int boundary(String text, int end) {
        if (end > 0 && end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))
                && Character.isLowSurrogate(text.charAt(end))) return end - 1;
        return end;
    }
}
