package net.micode.notes;

import net.micode.notes.ai.AgentWritePolicy;

/** Standalone JVM regression checks; no Android runtime, network or model service. */
public final class AgentWritePolicyChecks {
    public static void main(String[] args) {
        String[][] cases = {
            {"整理这篇便签", "reply"}, {"总结内容", "reply"},
            {"提取待办", "reply"}, {"生成思维导图", "reply"},
            {"润色文字", "reply"}, {"解释这段内容", "reply"},
            {"总结《保存方案》", "reply"}, {"总结之前保存过的便签", "reply"},
            {"生成摘要不要保存", "reply"}, {"只在对话中总结并保存", "reply"},
            {"把摘要追加到当前便签", "append"}, {"把结果添加到当前便签", "append"},
            {"把摘要另存为新便签", "new"}, {"生成导图保存到原便签", "map"},
            {"把结果替换原便签", "replace"}, {"总结内容并保存", "current"}
        };
        for (String[] item : cases) {
            String actual = AgentWritePolicy.resolve(item[0], true);
            if (!item[1].equals(actual)) {
                throw new AssertionError(item[0] + " expected " + item[1] + " got " + actual);
            }
        }
        String[][] newNoteCases = {
            {"请你将这些内容整合成一个新便签", "new"},
            {"请将这页内容整理成一个新便签", "new"},
            {"把刚才的结果整理成新便签", "new"},
            {"请把这些内容汇总为一篇新的笔记", "new"},
            {"请把这些内容转换成一张新便签", "new"},
            {"请把这些内容变成一张新的便签", "new"},
            {"生成一个新便签", "new"},
            {"创建一个新的便签", "new"},
            {"这些内容可以整理成一个新便签吗", "new"},
            {"请不要将这些内容整合成一个新便签", "reply"},
            {"不用把这页内容整理成新便签", "reply"},
            {"无需把这页内容整理成新便签", "reply"},
            {"只在聊天中把这些内容整理成新便签", "reply"},
            {"把这些内容整理成新便签，但不要保存", "reply"},
            {"请说明如何把这些内容整合成一个新便签", "reply"},
            {"我已经把内容整合成一个新便签了，帮我总结它", "reply"},
            {"总结《把内容整理成一个新便签》", "reply"},
            {"生成一个新便签模板", "reply"},
            {"请你将这些内容整合一下", "reply"},
            {"请总结所有便签里的待办", "reply"}
        };
        for (boolean currentNote : new boolean[] {false, true}) {
            for (String[] item : newNoteCases) {
                String actual = AgentWritePolicy.resolve(item[0], currentNote);
                if (!item[1].equals(actual)) {
                    throw new AssertionError(item[0] + " currentNote=" + currentNote
                            + " expected " + item[1] + " got " + actual);
                }
            }
        }
        String[][] contexts = {
            {"总结内容", "reply", "reply"},
            {"总结内容并保存", "new", "current"},
            {"把摘要保存下来", "new", "current"},
            {"把结果写入便签", "new", "append"},
            {"把摘要追加到便签", "new", "append"},
            {"把结果加入到《课程计划》", "append", "append"},
            {"把《课程笔记》的摘要保存到《工作计划》", "current", "current"},
            {"把《课程笔记》的摘要整理并保存", "new", "current"},
            {"把这些内容整合成一个新便签", "new", "new"},
            {"生成思维导图并保存", "new", "map"},
            {"生成导图并保存到《课程计划》", "map", "map"},
            {"将内容保存到《不要保存》", "current", "current"},
            {"不要将内容写入《工作计划》", "reply", "reply"},
            {"把内容写入当前便签", "append", "append"},
            {"把摘要加入到学习计划便签", "append", "append"},
            {"将图片识别文字整理成新便签", "new", "new"},
            {"识别文字并保存", "new", "current"},
            {"只在聊天中总结并保存", "reply", "reply"}
        };
        for (String[] item : contexts) {
            check(item[1], AgentWritePolicy.resolve(item[0], false), item[0] + " home");
            check(item[2], AgentWritePolicy.resolve(item[0], true), item[0] + " editor");
        }
        check("工作计划", AgentWritePolicy.targetTitle("把《课程笔记》的摘要保存到《工作计划》"), "Destination, not source");
        check("课程 笔记", AgentWritePolicy.targetTitle("把结果写入《课程 笔记》"), "Title preserves spaces");
        check("学习计划", AgentWritePolicy.targetTitle("把摘要加入到学习计划便签"), "Unquoted destination");
        check("", AgentWritePolicy.targetTitle("总结《保存方案》并保存"), "A source title is not a destination");
        check("current", AgentWritePolicy.resolve("把识别结果保存到《工作计划》", false), "Attachment keeps named target");
        check("true", String.valueOf(AgentWritePolicy.refersToConversation("写入便签")), "Save last chat result");
        check("false", String.valueOf(AgentWritePolicy.refersToConversation("总结《这些内容》并保存")), "Quoted source is not chat data");
        check("true", String.valueOf(AgentWritePolicy.refersToConversation("将这个内容整合成新便签")), "Common conversation reference");
        check("false", String.valueOf(AgentWritePolicy.requiresTargetLookup("追加到当前便签", true)), "Editor current stays bound");
        check("true", String.valueOf(AgentWritePolicy.requiresTargetLookup("追加到当前便签", false)), "Home has no implicit current");
        check("true", String.valueOf(AgentWritePolicy.requiresTargetLookup("写入《其他笔记》", true)), "Named target overrides editor");
        check("true", String.valueOf(AgentWritePolicy.requiresTargetLookup("追加到那个便签", true)), "Ambiguous other target needs choice");
        check("new", AgentWritePolicy.confirm("new", "apply"), "New confirmation never reinterprets label");
        check("append", AgentWritePolicy.confirm("append", "apply"), "Append confirmation stays append");
        check("replace", AgentWritePolicy.confirm("replace", "apply"), "Replace confirmation stays replace");
        check("append", AgentWritePolicy.confirm("current", "append"), "User chooses append");
        check("replace", AgentWritePolicy.confirm("current", "replace"), "User chooses replace");
        for (String[] invalid : new String[][] {{"reply", "apply"}, {"current", "apply"}, {"new", "append"}}) {
            try {
                AgentWritePolicy.confirm(invalid[0], invalid[1]);
                throw new AssertionError("Invalid confirmation must fail");
            } catch (IllegalArgumentException expected) { }
        }
        System.out.println((cases.length + 2 * newNoteCases.length + 2 * contexts.length + 20)
                + " write-policy checks passed");
    }

    private static void check(String expected, String actual, String name) {
        if (!expected.equals(actual)) throw new AssertionError(name + " expected " + expected + " got " + actual);
    }
}
