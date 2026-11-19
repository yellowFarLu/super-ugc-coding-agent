package com.dimension.codeassistant.compliance;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 生产降级用的正则脱敏，仅在 Presidio 不可用时启用，并在结果中标记 degraded。
 */
final class RegexPiiRedactor {

    private static final Pattern PHONE = Pattern.compile("1[3-9]\\d{9}");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern ID_CARD = Pattern.compile("\\d{17}[\\dXx]");

    private RegexPiiRedactor() {
    }

    static Result redact(String text) {
        List<String> rules = new ArrayList<>();
        String redacted = text;
        redacted = replace(redacted, ID_CARD, "<ID_CARD>", "ID_CARD", rules);
        redacted = replace(redacted, EMAIL, "<EMAIL>", "EMAIL", rules);
        redacted = replace(redacted, PHONE, "<PHONE>", "PHONE", rules);
        return new Result(redacted, rules);
    }

    private static String replace(String text, Pattern pattern, String placeholder, String rule, List<String> rules) {
        Matcher matcher = pattern.matcher(text);
        if (!matcher.find()) {
            return text;
        }
        rules.add(rule);
        return matcher.replaceAll(placeholder);
    }

    record Result(String text, List<String> rules) {
    }
}
