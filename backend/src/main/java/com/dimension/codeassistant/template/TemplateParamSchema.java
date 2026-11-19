package com.dimension.codeassistant.template;

import java.util.regex.Pattern;

/**
 * 单个模板参数的声明。默认值可为空；有默认值时缺省或非法输入都会回退到默认值并产生 warning。
 */
public record TemplateParamSchema(
        String name,
        String label,
        TemplateParamType type,
        boolean required,
        String defaultValue,
        String group) {

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    /**
     * @return null 表示合法，否则返回具体原因
     */
    public String validateValue(String value) {
        if (value == null || value.isBlank()) {
            return "不能为空";
        }
        String trimmed = value.trim();
        return switch (type) {
            case NUMBER -> isNumber(trimmed) ? null : "必须是数字";
            case BOOLEAN -> isBoolean(trimmed) ? null : "必须是 true 或 false";
            case VARIABLE -> IDENTIFIER.matcher(trimmed).matches() ? null : "必须是合法标识符";
            case STRING -> trimmed.length() <= 500 ? null : "长度不能超过 500";
        };
    }

    private static boolean isNumber(String value) {
        try {
            Double.parseDouble(value);
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static boolean isBoolean(String value) {
        return "true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value);
    }
}
