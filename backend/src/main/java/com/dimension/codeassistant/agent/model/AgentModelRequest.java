package com.dimension.codeassistant.agent.model;

import com.dimension.codeassistant.agent.tool.ToolSchema;
import java.util.List;

public record AgentModelRequest(String prompt, String imageDataUrl, List<ToolSchema> tools) {
}
