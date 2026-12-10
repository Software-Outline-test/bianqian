package net.micode.notes;

import net.micode.notes.tool.NotePreview;

/** Display regression tests, including Unicode truncation and saved-title fallback. */
public final class NotePreviewChecks {
    private static int checks;

    private static void check(String expected, String actual) {
        checks++;
        if (!expected.equals(actual)) { throw new AssertionError("Expected [" + expected + "] got [" + actual + "]"); }
    }

    public static void main(String[] args) {
        check("", NotePreview.excerpt(null, 10));
        check("", NotePreview.excerpt("text", 0));
        check("", NotePreview.excerpt("text", -1));
        check("", NotePreview.excerpt(" \n\t\u3000\u00a0", 10));
        check("课程 重点 示例", NotePreview.excerpt(" 课程\r\n重点\t 示例 ", 20));
        check("A B C", NotePreview.excerpt("A\u00a0B\u3000C", 10));
        check("abc", NotePreview.excerpt("abc", 3));
        check("ab\u2026", NotePreview.excerpt("abc", 2));
        check("\ud83d\ude00\u2026", NotePreview.excerpt("\ud83d\ude00\ud83d\ude80", 1));
        check("\ud83d\ude00\ud83d\ude80", NotePreview.excerpt("\ud83d\ude00\ud83d\ude80", 2));
        check("A\u2026", NotePreview.excerpt("A B C", 2));
        check("标题", NotePreview.title(" 标题 ", "保留正文"));
        check("第一句。", NotePreview.title("", "\n □ 第一句。后续内容"));
        check("", NotePreview.title(null, null));
        System.out.println(checks + " note-preview regression checks passed");
    }
}
