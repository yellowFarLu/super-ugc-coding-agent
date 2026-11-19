package com.dimension.codeassistant.orchestration;

import java.util.List;

public record ChatResponse(String turnId, String content, List<String> codeBlocks) {
}
