package com.dimension.codeassistant.taskplan;

import java.time.Instant;

public record TaskCheckpoint(
        String taskId,
        int stepIndex,
        TaskState state,
        String payloadJson,
        Instant updatedAt) {
}
