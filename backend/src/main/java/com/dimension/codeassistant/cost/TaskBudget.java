package com.dimension.codeassistant.cost;

/**
 * 单任务成本预算：token 与迭代双上限。
 */
public record TaskBudget(long maxTokens, int maxIterations) {

    public TaskBudget {
        if (maxTokens <= 0) {
            throw new IllegalArgumentException("maxTokens must be > 0");
        }
        if (maxIterations <= 0) {
            throw new IllegalArgumentException("maxIterations must be > 0");
        }
    }
}
