package com.dimension.codeassistant.snapshot;

import java.time.Instant;

public record Snapshot(
        String snapshotId,
        String projectId,
        long version,
        String beforeCode,
        String afterCode,
        String variablesJson,
        String assetsJson,
        String sourceSessionId,
        String traceId,
        String revertedFrom,
        Instant createdAt) {
}
