package net.micode.notes.ai;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Native destination defaults; note text and model responses cannot change this selection. */
public final class AgentWritePolicy {
    public static final String REPLY_ONLY = "reply";
    public static final String CURRENT = "current";
    private static final String NEW_NOTE_REQUEST =
            "(?:整理|整合|汇总|生成|转换|转化|变|保存|存|记)(?:一下)?"
                    + "(?:成|为|到|出|入)?(?:一个|一张|一篇|一条|一份)?"
                    + "新(?:的)?(?:便签|笔记)(?!模板|的模板)";

    private AgentWritePolicy() {}

    public static boolean usesAttachment(String command, boolean currentNote, boolean attached) {
        if (!attached) return false;
        if (command.contains("《")) return false;
        if (!currentNote) return true;
        if (command.contains("当前") || command.contains("这篇") || command.contains("这张"))
            return false;
        return command.contains("附加")
                || command.contains("识别")
                || command.contains("图片")
                || command.contains("片段")
                || command.contains("粘贴");
    }

    public static String resolve(String command, boolean currentNote) {
        // Attachments identify source material; they never override the user's destination.
        String text = command.toLowerCase(Locale.ROOT)
                .replaceAll("《[^》]*》|「[^」]*」|“[^”]*”", "");
        if (chatOnly(text) || (!explicitWrite(text) && targetTitle(command).isEmpty())) return REPLY_ONLY;
        boolean diagram =
                text.contains("思维导图")
                        || text.contains("导图")
                        || text.contains("mind map")
                        || text.contains("mindmap");
        if (text.contains("另存")
                || text.contains("新便签")
                || text.contains("新的便签")
                || newNoteRequest(text)
                || text.contains("新建") && !diagram
                || text.contains("new note")) return "new";
        // A search result is a source, never an implicit write destination.
        boolean existing = currentNote || namesExistingTarget(command);
        if (!existing) return "new";
        if (diagram) return "map";
        if (text.contains("不要修改") || text.contains("不修改") || text.contains("保留原文不动")) return "new";
        if (text.contains("追加") || text.contains("append") || text.contains("加入")
                || text.contains("添加到") || text.contains("添加至")
                || text.contains("写入") || text.contains("填入")) return "append";
        if (text.contains("替换") || text.contains("覆盖") || text.contains("replace")) return "replace";
        if (text.contains("参考版")
                || text.contains("修改")
                || text.contains("改写")
                || text.contains("改成")
                || text.contains("改为")) return "replace";
        return CURRENT;
    }

    /** Only a destination after a write verb is a target; a quoted source title is not. */
    public static String targetTitle(String command) {
        if (command == null || chatOnly(command)) return "";
        String verb = "(?:追加|添加|加入|写入|填入|保存|存|覆盖|替换|更新|写回)";
        String prefix = verb + "\\s*(?:到|至|进|入|在)?\\s*(?:名为)?\\s*(?:便签|笔记)?\\s*";
        Matcher quoted = Pattern.compile(prefix + "[《「“]([^》」”\\r\\n]{1,512})[》」”]")
                .matcher(command);
        String title = "";
        while (quoted.find()) title = quoted.group(1).trim();
        if (!title.isEmpty()) return title;
        Matcher plain = Pattern.compile("(?:追加到|添加到|加入到|写入|填入|保存到|覆盖|替换)"
                + "(?:到|至|进|入|在)?\\s*(?:名为)?\\s*([^，。；;\\r\\n《》]{1,120}?)(?:的)?(?:便签|笔记)")
                .matcher(command);
        while (plain.find()) {
            String value = plain.group(1).trim();
            if (!value.matches("当前|这张|这篇|这个|原|原来的|那个|指定|已有|现有|其他|其它|新|新的|一个新|一张新"))
                title = value;
        }
        return title;
    }

    public static boolean namesExistingTarget(String command) {
        if (!targetTitle(command).isEmpty()) return true;
        return command.matches("(?s).*(追加|加入|添加|写入|填入|保存|替换|覆盖|更新|写回)"
                + "[^，。；;\\n]{0,12}(当前|原来|原|那个|指定|已有|现有|其他|其它)(的)?(便签|笔记).*");
    }

    public static boolean requiresTargetLookup(String command, boolean currentNote) {
        if (!targetTitle(command).isEmpty()) return true;
        if (command.matches("(?s).*(追加|加入|添加|写入|填入|保存|替换|覆盖|更新|写回)"
                + "[^，。；;\\n]{0,12}(那个|指定|已有|现有|其他|其它)(的)?(便签|笔记).*")) return true;
        return !currentNote && namesExistingTarget(command);
    }

    public static boolean refersToConversation(String command) {
        String text = command.replaceAll("《[^》]*》|「[^」]*」|“[^”]*”", "").trim();
        return text.matches("(?s).*(这些内容|这个内容|这段内容|这页内容|以上内容|上述内容|这个结果|这些结果|这段对话|聊天内容|"
                + "刚才.{0,8}(内容|结果|总结|回复)|上面.{0,8}(内容|结果|总结|回复)).*")
                || text.matches("(?:请|请你|帮我)?(?:保存|写入便签|新建便签|另存为新便签|保存结果)(?:一下|下来|吧)?");
    }

    /** Confirmation buttons have fixed IDs. Their translated labels never change the destination. */
    public static String confirm(String mode, String choice) {
        if (CURRENT.equals(mode) && ("append".equals(choice) || "replace".equals(choice))) return choice;
        if (("new".equals(mode) || "append".equals(mode) || "replace".equals(mode))
                && "apply".equals(choice)) return mode;
        throw new IllegalArgumentException("Invalid destination confirmation");
    }

    private static boolean chatOnly(String text) {
        String request = text.toLowerCase(Locale.ROOT).replaceAll("《[^》]*》|「[^」]*」|“[^”]*”", "");
        return request.matches("(?s).*(只在对话|只在聊天|仅在对话|仅在聊天|只回复|不要保存|不用保存|无需保存|不要写入|不写入|do not save|chat only).*")
                || request.matches("(?s).*(不要|不用|无需|(?<!识)别)[^，。；;\\n]{0,40}(写入|保存|追加|加入|添加到).*");
    }

    private static boolean explicitWrite(String text) {
        if (chatOnly(text)) {
            return false;
        }
        String request = text.replaceAll(
                "(不要|不用|无需|(?<!识)别|不)(直接)?(另存|创建|新建|追加|附加|写回|替换|覆盖)", "")
                .replaceAll("保存(过|的|了)", "");
        return newNoteRequest(request)
                || request.matches("(?s).*(保存|另存|写入|写回|追加|加入到.*便签|添加到.*便签|添加至.*便签|填入.*便签|新建.*便签|创建.*便签|更新.*便签|修改.*便签|覆盖.*便签|替换.*便签|save|append|write.*note).*");
    }

    /** Recognize an explicit new-note result, while keeping negations and explanations read-only. */
    private static boolean newNoteRequest(String text) {
        String normalized = text.replaceAll("\\s+", "");
        if (normalized.matches("(?s).*(不要|不用|无需|不必|不需要|(?<!识)别|不)(直接)?"
                + "[^，。；;\\n]{0,80}" + NEW_NOTE_REQUEST + ".*")) return false;
        if (normalized.matches("(?s).*(如何|怎么|怎样|已经|曾经)"
                + "[^，。；;\\n]{0,80}" + NEW_NOTE_REQUEST + ".*")) return false;
        return normalized.matches("(?s).*" + NEW_NOTE_REQUEST + ".*");
    }

    public static String label(String mode) {
        switch (mode) {
            case REPLY_ONLY:
                return "只在对话里回复，不修改或创建便签";
            case "map":
                return "更新原便签的导图 · 保留正文";
            case "append":
                return "追加到原便签 · 保留已有内容";
            case "replace":
                return "替换原便签正文 · 可撤销";
            case "new":
                return "另存新便签 · 原便签不变";
            case CURRENT:
                return "保存到已定位的便签 · 选择追加或覆盖";
            default:
                return "按任务确定位置 · 不明确时先询问";
        }
    }
}
