package com.dimension.codeassistant.eval;

import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Component;

/**
 * 规则优先的 badcase 归类：错误信号（运行时/静态检查）优先，其次看提问与回答内容。
 * 未命中任何规则归 OTHER，并保留原始信号供人工复核。
 */
@Component
public class BadcaseClassifier {

    private static final List<String> SYNTAX_SIGNALS = List.of(
            "syntaxerror", "syntax error", "语法错误", "unexpected symbol", "expected 'end'",
            "unexpected end of file", "missing 'end'");

    private static final List<String> API_SIGNALS = List.of(
            "attempt to call a nil value", "unknown api", "api not found", "不存在的接口",
            "接口不存在", "没有这个函数", "unknown function");

    private static final List<String> ASSET_SIGNALS = List.of(
            "resid", "资源不存在", "素材不存在", "resource not found", "missing asset",
            "texture not found", "图片不存在");

    private static final List<String> CONTEXT_SIGNALS = List.of(
            "读不到工程", "上下文", "上次", "前面说的", "未选中", "context missing", "no context");

    private static final List<String> RECALL_SIGNALS = List.of(
            "没查到", "未检索到", "知识库没有", "召回", "no relevant document", "not found in knowledge");

    public BadcaseType classify(String userInput, String assistantOutput, String errorSignal) {
        String signal = lower(errorSignal);
        BadcaseType fromSignal = match(signal);
        if (fromSignal != null) {
            return fromSignal;
        }
        BadcaseType fromTurn = match(lower(userInput) + "\n" + lower(assistantOutput));
        return fromTurn == null ? BadcaseType.OTHER : fromTurn;
    }

    private BadcaseType match(String text) {
        if (text.isBlank()) {
            return null;
        }
        if (containsAny(text, SYNTAX_SIGNALS)) {
            return BadcaseType.SYNTAX;
        }
        if (containsAny(text, API_SIGNALS)) {
            return BadcaseType.API;
        }
        if (containsAny(text, ASSET_SIGNALS)) {
            return BadcaseType.ASSET;
        }
        if (containsAny(text, CONTEXT_SIGNALS)) {
            return BadcaseType.CONTEXT;
        }
        if (containsAny(text, RECALL_SIGNALS)) {
            return BadcaseType.RECALL;
        }
        return null;
    }

    private boolean containsAny(String text, List<String> keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}
