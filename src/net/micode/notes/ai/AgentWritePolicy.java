package net.micode.notes.ai;

import java.util.Locale;

/** Native destination defaults; note text and model responses cannot change this selection. */
public final class AgentWritePolicy {
    private AgentWritePolicy() { }

    /** Keep an earlier OCR attachment from overriding an explicitly selected note. */
    public static boolean usesAttachment(String command, boolean currentNote, boolean attached) {
        if (!attached || command.contains("《")) {
            return false;
        }
        if (!currentNote) {
            return true;
        }
        if (command.contains("当前") || command.contains("这篇") || command.contains("这张")) {
            return false;
        }
        return command.contains("附加")
                || command.contains("识别")
                || command.contains("图片")
                || command.contains("片段")
                || command.contains("粘贴");
    }

    /** Choose the destination locally before accepting a model's proposed tool call. */
    public static String resolve(String command, boolean currentNote, boolean attachedInput) {
        attachedInput = usesAttachment(command, currentNote, attachedInput);
        String text = command.toLowerCase(Locale.ROOT);
        text = text.replaceAll("(不要|不用|无需|别|不)(另存|新建|创建|生成)(为|成)?(一张|一个)?(新便签|便签)?", "");
        boolean diagram =
                text.contains("思维导图")
                        || text.contains("导图")
                        || text.contains("mind map")
                        || text.contains("mindmap");
        boolean currentSource =
                currentNote
                        && (text.contains("当前")
                                || text.contains("这篇")
                                || text.contains("这张")
                                || text.contains("this note"));
        // Explicit copies and independent sources precede the in-place defaults.
        if (text.contains("另存")
                || text.contains("新便签")
                || text.contains("新建") && !diagram
                || text.contains("new note")
                || text.contains("多篇")
                || text.contains("多张")
                || text.contains("两篇")
                || text.contains("三篇")
                || attachedInput && !currentSource) {
            return "new";
        }
        // A diagram updates only the structured field; the original body stays intact.
        if (diagram) {
            return "map";
        }
        if (text.contains("不要修改") || text.contains("不修改") || text.contains("保留原文不动")) {
            return "new";
        }
        if (text.contains("追加") || text.contains("append")) {
            return "append";
        }
        if (text.contains("替换") || text.contains("replace")) {
            return "replace";
        }
        if (text.contains("参考版")
                || text.contains("修改")
                || text.contains("改写")
                || text.contains("改成")
                || text.contains("改为")) {
            return "replace";
        }
        if (text.contains("摘要")
                || text.contains("总结")
                || text.contains("待办")
                || text.contains("summar")
                || text.contains("todo")) {
            return "append";
        }
        if (text.contains("整理") || text.contains("润色") || text.contains("polish")) {
            return "replace";
        }
        return "ask";
    }

    public static String label(String mode) {
        switch (mode) {
            case "map":
                return "更新原便签的导图 · 保留正文";
            case "append":
                return "追加到原便签 · 保留已有内容";
            case "replace":
                return "替换原便签正文 · 可撤销";
            case "new":
                return "另存新便签 · 原便签不变";
            default:
                return "按任务确定位置 · 不明确时先询问";
        }
    }
}
