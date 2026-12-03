package com.dimension.codeassistant.memory.history;

public record HistoricalEventQuery(
        String userId,
        String intent,
        String projectId,
        String sessionId,
        boolean crossSession,
        boolean crossProject,
        int limit) {

    public HistoricalEventQuery {
        limit = limit <= 0 ? 5 : limit;
    }
}
