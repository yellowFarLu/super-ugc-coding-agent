package com.dimension.codeassistant.agent.task;

import java.time.Instant;
import java.util.List;

public record ProductDocument(
        String taskId,
        int version,
        String markdown,
        List<DocumentSource> sources,
        List<String> assumptions,
        String contentHash,
        String confirmedBy,
        Instant confirmedAt,
        Instant createdAt) {
}
