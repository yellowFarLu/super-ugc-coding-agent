package com.dimension.codeassistant.memory;

import java.time.Instant;

public record MemoryExtractionJob(
        String jobId,
        String userId,
        String sessionId,
        String turnId,
        String userMessage,
        String assistantMessage,
        String status,
        int attemptCount,
        Instant nextRetryAt,
        String lastError,
        Instant createdAt,
        Instant updatedAt) {
}
