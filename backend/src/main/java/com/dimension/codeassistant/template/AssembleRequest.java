package com.dimension.codeassistant.template;

import java.util.Map;

public record AssembleRequest(
        String userId,
        String sessionId,
        String turnId,
        String templateId,
        Map<String, String> params,
        boolean confirmed) {

    public AssembleRequest {
        params = Map.copyOf(params == null ? Map.of() : params);
    }
}
