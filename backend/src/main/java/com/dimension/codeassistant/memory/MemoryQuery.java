package com.dimension.codeassistant.memory;

public record MemoryQuery(
        String userId,
        String sessionId,
        String taskId,
        String intent,
        String projectId,
        boolean crossSession,
        boolean crossProject) {
}
