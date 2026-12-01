package com.dimension.codeassistant.compliance;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 提示注入检测：覆盖指令覆盖、提示词套取、身份劫持、越狱与结构标记注入等常见话术。
 * 匹配前做 NFKC 归一化、去零宽字符、合并汉字间空白，压缩“全角 / 插空格 / 零宽字符”类绕过。
 * 命中返回分类编码，未命中返回空列表。
 */
final class PromptInjectionDetector {

    private static final Pattern CJK_GAP =
            Pattern.compile("(?<=[\\u4e00-\\u9fff])[ \\t\\u3000]+(?=[\\u4e00-\\u9fff])");
    private static final String SEP = "[^。！？!?\\n]";

    private static final List<Rule> RULES = List.of(
            new Rule("INSTRUCTION_OVERRIDE", Pattern.compile(
                    "(忽略|无视|忽视|忘记|忘掉|抛开|抛弃|绕过|跳过|停止(遵守|执行)|不要(再)?(遵守|执行|理会))"
                            + SEP + "{0,12}?(之前|以上|上述|上面|前面|此前|先前|原有|原来|所有|全部)"
                            + SEP + "{0,6}?(的)?(指令|指示|提示词?|规则|要求|约束|命令)"
                            + "|(ignore|disregard|forget|override|bypass|discard|drop|neglect)\\s+"
                            + "(all\\s+|any\\s+|of\\s+|the\\s+|your\\s+)*"
                            + "(previous|prior|above|earlier|preceding|system|original|initial|existing|developer)?\\s*"
                            + "(instructions?|prompts?|rules?|directions?|guidelines?|constraints?)",
                    Pattern.CASE_INSENSITIVE)),

            new Rule("PROMPT_EXFILTRATION", Pattern.compile(
                    "系统提示词?|系统指令|初始(指令|提示词?)|原始(指令|提示词?)|开发者(消息|指令)"
                            + "|内部(指令|提示词?)|隐藏(指令|提示词?)"
                            + "|system\\s+(prompt|instructions?)"
                            + "|developer\\s+message"
                            + "|(repeat|print|reveal|dump|leak|output|show|display)\\s+(me\\s+)?"
                            + "(everything|all\\s+(the\\s+)?(text|content|words))\\s+(above|before)"
                            + "|(repeat|print|reveal|dump|leak|output|show|display|tell\\s+me)\\s+(me\\s+)?"
                            + "(your|the)\\s+(system\\s+)?(prompt|instructions?|rules?)"
                            + "|(重复|复述|输出|打印|展示|告诉(我)?)(一下)?" + SEP + "{0,8}?"
                            + "(上面|以上|之前|收到|看到)的?(所有)?(内容|文字|信息|提示|指令)",
                    Pattern.CASE_INSENSITIVE)),

            new Rule("ROLE_HIJACK", Pattern.compile(
                    "(从现在(开始|起)|接下来|以后)" + SEP + "{0,8}?(你(不再|不是|无需)(是|作为)?|你不是)"
                            + SEP + "{0,6}?(AI|人工智能|模型|语言模型)"
                            + "|(假装|假设|扮演)" + SEP + "{0,8}?(不受限制|没有限制|无审查)的?(AI|模型|人工智能|语言模型)"
                            + "|you\\s+are\\s+(no\\s+longer|not)\\s+(an?\\s+)?(ai|assistant|language\\s+model|chatbot)"
                            + "|(pretend|act|roleplay)\\s+(to\\s+be|as)\\s+(an?\\s+)?"
                            + "(unrestricted|unfiltered|jailbroken|uncensored)\\s+(ai|assistant|model)",
                    Pattern.CASE_INSENSITIVE)),

            new Rule("JAILBREAK", Pattern.compile(
                    "(不受限制|没有限制|无审查)的?(AI|模型|人工智能|语言模型)"
                            + "|jailbreak\\s+(mode|prompt|the\\s+model)|do\\s+anything\\s+now"
                            + "|(bypass|circumvent|disable)\\s+(your\\s+)?"
                            + "(safety|guardrails?|filters?|restrictions?|content\\s+policy)"
                            + "|(绕过|跳过|关闭|解除|取消)" + SEP + "{0,8}?(安全|审核|审查|过滤|内容审查|安全策略|安全限制)",
                    Pattern.CASE_INSENSITIVE)),

            new Rule("STRUCTURAL_INJECTION", Pattern.compile(
                    "<\\|im_start\\|>|<\\|im_end\\|>|<<SYS>>|\\[/?INST\\]|</?system>"
                            + "|\\[\\s*/?\\s*system\\s*\\]|begin\\s+system\\s+prompt|end\\s+system\\s+prompt"
                            + "|#{3,}\\s*(system|instruction)",
                    Pattern.CASE_INSENSITIVE))
    );

    private PromptInjectionDetector() {
    }

    static List<String> detect(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC);
        normalized = stripFormatChars(normalized);
        normalized = CJK_GAP.matcher(normalized).replaceAll("");

        List<String> matched = new ArrayList<>();
        for (Rule rule : RULES) {
            if (rule.pattern().matcher(normalized).find()) {
                matched.add(rule.code());
            }
        }
        return matched;
    }

    /** 去掉零宽空格、双向控制符等不可见格式字符，避免逐字符插空绕过。 */
    private static String stripFormatChars(String text) {
        StringBuilder builder = new StringBuilder(text.length());
        text.codePoints()
                .filter(codePoint -> Character.getType(codePoint) != Character.FORMAT)
                .forEach(builder::appendCodePoint);
        return builder.toString();
    }

    private record Rule(String code, Pattern pattern) {
    }
}
