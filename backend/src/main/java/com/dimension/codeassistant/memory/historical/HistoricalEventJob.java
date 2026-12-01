package com.dimension.codeassistant.memory.historical;

import java.time.Instant;

/** 历史事件提炼作业（Flyway V19 historical_event_job）。 */
public record HistoricalEventJob(
        String jobId,
        String taskId,
        String userId,
        String sessionId,
        String status,
        int attemptCount,
        Instant nextRetryAt,
        String lastError,
        Instant createdAt,
        Instant updatedAt) {
}
