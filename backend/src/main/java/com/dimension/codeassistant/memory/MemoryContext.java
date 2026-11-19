package com.dimension.codeassistant.memory;

public record MemoryContext(String sessionId, String userId, boolean crossSession, boolean crossProject) {

    public static MemoryContext session(String sessionId) {
        return new MemoryContext(sessionId, null, false, false);
    }
}
