package com.dimension.codeassistant.compliance;

import java.time.Instant;

public record ComplianceIntercept(
        String id,
        String direction,
        String action,
        String rule,
        String digest,
        String sessionId,
        String userId,
        String content,
        Instant createdAt) {
}
