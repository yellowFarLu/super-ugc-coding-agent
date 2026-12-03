package com.dimension.codeassistant.memory;

import java.time.Instant;

public record UserMemory(
        String memoryId,
        String userId,
        MemoryCategory category,
        String name,
        String content,
        MemorySource source,
        String sourceSessionId,
        Instant createdAt,
        Instant updatedAt) {
}
