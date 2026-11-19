package com.dimension.codeassistant.session;

import java.time.Instant;

public record SessionRecord(
        String sessionId,
        String userId,
        String title,
        String status,
        Instant createdAt,
        Instant updatedAt) {

    public boolean active() {
        return "ACTIVE".equals(status);
    }
}
