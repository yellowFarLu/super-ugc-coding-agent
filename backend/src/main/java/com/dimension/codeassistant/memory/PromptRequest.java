package com.dimension.codeassistant.memory;

import java.util.List;

import com.dimension.codeassistant.agent.task.ProductDocument;
import com.dimension.codeassistant.agent.tool.ToolResult;

public record PromptRequest(
        String purpose,
        String systemRules,
        String taskConstraints,
        MemoryQuery memoryQuery,
        String projectContext,
        ProductDocument currentDocument,
        List<ToolResult> confirmedToolResults,
        String currentInput) {

    public PromptRequest {
        confirmedToolResults = List.copyOf(confirmedToolResults);
    }
}
