package com.dimension.codeassistant.agent.tool;

public record ToolExecutionContext(
        String userId,
        String sessionId,
        Integer confirmedDocumentVersion,
        boolean directUserAction) {
}
