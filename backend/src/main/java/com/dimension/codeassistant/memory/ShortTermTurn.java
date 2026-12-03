package com.dimension.codeassistant.memory;

import java.time.Instant;
import java.util.List;

public record ShortTermTurn(
        String turnId,
        String taskId,
        String userContent,
        String assistantContent,
        Instant createdAt,
        Integer documentVersion,
        List<String> toolSummaries) {
}
