package com.dimension.codeassistant.agent.task;

import java.time.Instant;

import com.fasterxml.jackson.databind.JsonNode;

public record AgentTaskEvent(
        String eventId,
        String taskId,
        String stepId,
        Integer documentVersion,
        String traceId,
        String turnId,
        String type,
        long durationMs,
        String status,
        String errorCode,
        JsonNode metadata,
        Instant createdAt) {
}
