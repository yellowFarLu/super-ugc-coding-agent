package com.dimension.codeassistant.compliance;

import java.util.List;

/**
 * 安全网关判定。degraded=true 表示 Presidio 不可用、已按生产降级用正则兜底并留痕。
 */
public record SafetyDecision(
        Action action,
        List<String> rules,
        String digest,
        String text,
        boolean degraded) {

    public enum Action {
        ALLOW,
        BLOCK,
        REDACT
    }

    public SafetyDecision {
        rules = List.copyOf(rules == null ? List.of() : rules);
    }

    public boolean blocked() {
        return action == Action.BLOCK;
    }

    public boolean allowed() {
        return action == Action.ALLOW;
    }

    public static SafetyDecision allow(String digest, String text) {
        return new SafetyDecision(Action.ALLOW, List.of(), digest, text, false);
    }
}
