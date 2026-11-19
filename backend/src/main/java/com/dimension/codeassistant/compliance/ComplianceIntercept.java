package com.dimension.codeassistant.compliance;

import java.time.Instant;

public record ComplianceIntercept(
        String id,
        String direction,
        String action,
        String rule,
        String digest,
        Instant createdAt) {
}
