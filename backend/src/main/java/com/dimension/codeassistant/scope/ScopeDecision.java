package com.dimension.codeassistant.scope;

/**
 * 范围判定结果。layer 标记结论来源：RULE / MODEL / DEGRADED（模型不可用时的降级放行）。
 */
public record ScopeDecision(Kind kind, String layer, String reason) {

    public enum Kind {
        IN_SCOPE,
        OUT_OF_SCOPE,
        UNCERTAIN
    }

    public static ScopeDecision inScope(String layer, String reason) {
        return new ScopeDecision(Kind.IN_SCOPE, layer, reason);
    }

    public static ScopeDecision outOfScope(String layer, String reason) {
        return new ScopeDecision(Kind.OUT_OF_SCOPE, layer, reason);
    }

    public static ScopeDecision uncertain() {
        return new ScopeDecision(Kind.UNCERTAIN, "RULE", "NEEDS_MODEL_CHECK");
    }

    public boolean outOfScope() {
        return kind == Kind.OUT_OF_SCOPE;
    }

    public boolean degraded() {
        return "DEGRADED".equals(layer);
    }
}
