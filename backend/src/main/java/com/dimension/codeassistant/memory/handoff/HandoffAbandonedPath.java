package com.dimension.codeassistant.memory.handoff;

import java.time.Instant;

/** 交接清单第四层：已放弃路径及原因。 */
public record HandoffAbandonedPath(
        Long pathId,
        String taskId,
        String pathSummary,
        String reason,
        Instant createdAt) {
}
