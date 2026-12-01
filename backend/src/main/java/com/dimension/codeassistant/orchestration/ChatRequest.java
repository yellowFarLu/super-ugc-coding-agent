package com.dimension.codeassistant.orchestration;

import jakarta.validation.constraints.NotBlank;

public record ChatRequest(@NotBlank String sessionId, @NotBlank String message, String scope, String image) {
}
