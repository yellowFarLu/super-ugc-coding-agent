package com.dimension.codeassistant.cost;

/**
 * 超 token 先压缩而不是直接终止；压缩后仍超限或轮次用尽才返回 STOP 兜底。
 */
public record BudgetDecision(Action action, String reason) {

    public enum Action {
        OK,
        COMPRESS,
        STOP
    }

    public static BudgetDecision ok() {
        return new BudgetDecision(Action.OK, null);
    }

    public static BudgetDecision compress(String reason) {
        return new BudgetDecision(Action.COMPRESS, reason);
    }

    public static BudgetDecision stop(String reason) {
        return new BudgetDecision(Action.STOP, reason);
    }

    public boolean shouldStop() {
        return action == Action.STOP;
    }
}
