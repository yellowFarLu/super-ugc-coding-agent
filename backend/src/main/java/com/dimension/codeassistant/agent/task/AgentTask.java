package com.dimension.codeassistant.agent.task;

import java.time.Instant;

import com.dimension.codeassistant.taskplan.TaskState;

public record AgentTask(
        String taskId,
        String sessionId,
        String userId,
        String source,
        TaskState state,
        WaitReason waitReason,
        int currentStep,
        Integer currentDocumentVersion,
        boolean active,
        Instant createdAt,
        Instant updatedAt,
        Instant completedAt) {
}
