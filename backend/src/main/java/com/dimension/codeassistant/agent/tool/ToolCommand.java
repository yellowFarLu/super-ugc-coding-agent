package com.dimension.codeassistant.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;

public record ToolCommand(String taskId, String stepId, JsonNode arguments) {
}
