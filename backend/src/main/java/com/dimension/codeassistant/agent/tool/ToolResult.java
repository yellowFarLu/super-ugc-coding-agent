package com.dimension.codeassistant.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;

public record ToolResult(Status status, String content, JsonNode structuredData, String errorCode) {

    public enum Status {
        OK,
        WAITING,
        DENIED,
        FAILED
    }
}
