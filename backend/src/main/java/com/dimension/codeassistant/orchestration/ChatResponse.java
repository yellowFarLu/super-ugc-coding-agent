package com.dimension.codeassistant.orchestration;

import java.util.List;

import com.dimension.codeassistant.clarify.ClarifyCard;

public record ChatResponse(String turnId, String content, List<String> codeBlocks, ClarifyCard clarify) {

    public ChatResponse(String turnId, String content, List<String> codeBlocks) {
        this(turnId, content, codeBlocks, null);
    }
}
