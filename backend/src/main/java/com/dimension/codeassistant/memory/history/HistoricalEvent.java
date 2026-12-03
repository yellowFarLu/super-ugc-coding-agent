package com.dimension.codeassistant.memory.history;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

public record HistoricalEvent(
        String eventId,
        String parentId,
        String userId,
        String sessionId,
        String taskId,
        String projectId,
        String intent,
        String goal,
        String decisions,
        String executionSummary,
        String outcome,
        String reflection,
        long version,
        JsonNode sources,
        boolean active,
        String indexStatus,
        Instant createdAt) {
}
