package com.dimension.codeassistant.clarify;

import java.util.List;

public record ClarifyDecision(
        boolean needsClarify,
        boolean fallback,
        List<String> questions,
        List<String> missingElements,
        int attempt,
        String resolvedMessage) {

    public ClarifyDecision {
        questions = List.copyOf(questions == null ? List.of() : questions);
        missingElements = List.copyOf(missingElements == null ? List.of() : missingElements);
    }
}
