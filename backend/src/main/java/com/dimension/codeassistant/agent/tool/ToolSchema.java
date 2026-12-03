package com.dimension.codeassistant.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;

public record ToolSchema(String name, String description, JsonNode inputSchema) {
}
