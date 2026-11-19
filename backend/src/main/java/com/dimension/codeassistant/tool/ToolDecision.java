package com.dimension.codeassistant.tool;

/**
 * 权限决策结果。reason 用于审计与前端提示。
 */
public record ToolDecision(Decision decision, String reason) {

    public enum Decision {
        ALLOW,
        ASK,
        DENY
    }

    public static ToolDecision allow(String reason) {
        return new ToolDecision(Decision.ALLOW, reason);
    }

    public static ToolDecision ask(String reason) {
        return new ToolDecision(Decision.ASK, reason);
    }

    public static ToolDecision deny(String reason) {
        return new ToolDecision(Decision.DENY, reason);
    }
}
