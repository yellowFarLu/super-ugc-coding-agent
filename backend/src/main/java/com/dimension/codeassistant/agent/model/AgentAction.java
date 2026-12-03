package com.dimension.codeassistant.agent.model;

import com.fasterxml.jackson.databind.JsonNode;

public record AgentAction(Type type, String toolName, JsonNode arguments, String content) {

    public enum Type {
        ASK_USER,
        KNOWLEDGE_SEARCH,
        PRESENT_PRODUCT_DOCUMENT,
        TOOL_CALL,
        FINAL_RESPONSE
    }
}
