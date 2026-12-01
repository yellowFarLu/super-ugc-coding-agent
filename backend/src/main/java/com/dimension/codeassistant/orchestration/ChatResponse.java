package com.dimension.codeassistant.orchestration;

import java.util.List;

import com.dimension.codeassistant.clarify.ClarifyCard;

public record ChatResponse(
        String turnId,
        String content,
        List<String> codeBlocks,
        ClarifyCard clarify,
        String enrichedRequirement) {

    public ChatResponse(String turnId, String content, List<String> codeBlocks, ClarifyCard clarify) {
        this(turnId, content, codeBlocks, clarify, null);
    }

    public ChatResponse(String turnId, String content, List<String> codeBlocks) {
        this(turnId, content, codeBlocks, null, null);
    }
}
