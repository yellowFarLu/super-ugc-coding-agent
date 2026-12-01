package com.dimension.codeassistant.memory.handoff;

import java.time.Instant;

/**
 * 交接主表（交接清单第一层数据来源）。{@code originalRequirement} 即用户原始需求，
 * 渲染时必须位于所有层之前。
 */
public record Handoff(
        String taskId,
        String userId,
        String sessionId,
        String status,
        String originalRequirement,
        String currentGoal,
        String confirmedDocVersion,
        String waitingAction,
        String openQuestions,
        int version,
        Instant createdAt,
        Instant updatedAt) {
}
