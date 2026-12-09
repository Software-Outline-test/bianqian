package net.micode.notes;

import net.micode.notes.ai.AgentLibraryScan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Offline whole-library regression tests; no Android runtime or model/API requests. */
public final class AgentLibraryScanChecks {
    private static int checks;

    private static void check(boolean valid, String name) {
        if (!valid) throw new AssertionError(name);
        checks++;
    }

    private static final class Source implements AgentLibraryScan.Source {
        final List<AgentLibraryScan.Note> notes;
        int index;
        Source(List<AgentLibraryScan.Note> notes) { this.notes = notes; }
        public AgentLibraryScan.Note next() { return index < notes.size() ? notes.get(index++) : null; }
        public int total() { return notes.size(); }
        public void close() { }
    }

    private static AgentLibraryScan.Note note(int id, String body) {
        return new AgentLibraryScan.Note(id, "来源" + id, body, "2026-12-08", "2026-12-09");
    }

    public static void main(String[] args) throws Exception {
        check(AgentLibraryScan.requested("请你遍历所有便签，今天需要完成的任务有哪些"), "Chinese all notes");
        check(AgentLibraryScan.requested("总结我的全部便签"), "All notes summary");
        check(AgentLibraryScan.requested("请分析每一篇笔记"), "Every note");
        check(AgentLibraryScan.requested("Summarize all my notes"), "English all notes");
        check(!AgentLibraryScan.requested("请总结这个便签"), "Single note keeps tool workflow");
        check(!AgentLibraryScan.requested("不要遍历所有便签，只读当前便签"), "Negated scope");
        check(!AgentLibraryScan.requested("Don't read all notes"), "Negated English scope");
        check(!AgentLibraryScan.requested("总结所有学习标签的便签"), "A tag scope must not expand to whole library");
        check(!AgentLibraryScan.requested("总结这个文件夹的所有便签"), "A folder scope must not expand to whole library");

        List<AgentLibraryScan.Note> notes = new ArrayList<>();
        for (int i = 1; i <= 105; i++) notes.add(note(i, "UNIQUE_" + i + "_END □ 今天完成作业\n"));
        List<String> extracts = new ArrayList<>();
        List<String> merges = new ArrayList<>();
        AgentLibraryScan scan = new AgentLibraryScan((mode, data) -> {
            check(data.length() <= 2 * AgentLibraryScan.SUMMARY_CHARS + 2,
                    "Bounded input across extraction and reduction");
            if (mode.equals("extract")) extracts.add(data);
            else if (mode.equals("merge")) merges.add(data);
            return "summary";
        }, () -> false, (done, total, merging) -> { });
        AgentLibraryScan.Result result = scan.run(new Source(notes));
        String all = String.join("\n", extracts);
        check(result.notes == 105, "No three/ten/100-note cap");
        for (int i = 1; i <= 105; i++) check(all.contains("UNIQUE_" + i + "_END"), "Includes note " + i);
        check(extracts.size() > 1 && !merges.isEmpty(), "Batched extraction and hierarchical merge");

        StringBuilder longBody = new StringBuilder();
        for (int i = 0; i < 7000; i++) longBody.append("甲😀");
        longBody.append("LAST_TASK_AT_END");
        extracts.clear();
        result = scan.run(new Source(Arrays.asList(note(9, longBody.toString()), note(10, ""))));
        all = String.join("\n", extracts);
        check(result.notes == 2 && all.contains("LAST_TASK_AT_END"), "Reads long note to final character and empty note");
        for (String batch : extracts) {
            check(batch.length() <= AgentLibraryScan.BATCH_CHARS, "Extraction batch size");
            for (int i = 0; i < batch.length(); i++) {
                char c = batch.charAt(i);
                if (Character.isHighSurrogate(c)) {
                    check(i + 1 < batch.length() && Character.isLowSurrogate(batch.charAt(++i)), "Unicode intact");
                } else check(!Character.isLowSurrogate(c), "No isolated low surrogate");
            }
        }
        check(scan.run(new Source(new ArrayList<>())).notes == 0, "Empty library and reusable scanner");

        AtomicBoolean cancelled = new AtomicBoolean();
        AgentLibraryScan stopped = new AgentLibraryScan((mode, data) -> {
            cancelled.set(true); return "partial";
        }, cancelled::get, (done, total, merging) -> { });
        try {
            stopped.run(new Source(notes));
            throw new AssertionError("Cancelled scan must not return success");
        } catch (InterruptedException expected) { check(true, "Cancel stops before complete result"); }

        AgentLibraryScan failed = new AgentLibraryScan((mode, data) -> {
            throw new IllegalStateException("synthetic failure");
        }, () -> false, (done, total, merging) -> { });
        try {
            failed.run(new Source(notes));
            throw new AssertionError("Partial failure must not return success");
        } catch (IllegalStateException expected) { check(true, "Failure never yields false full-library claim"); }
        System.out.println("AgentLibraryScan checks passed: " + checks);
    }
}
