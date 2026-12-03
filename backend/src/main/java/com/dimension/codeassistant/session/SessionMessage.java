package com.dimension.codeassistant.session;

import java.time.Instant;

public record SessionMessage(
        String messageId,
        String sessionId,
        String role,
        String content,
        String image,
        Instant createdAt) {
}
