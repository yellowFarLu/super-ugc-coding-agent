package com.dimension.codeassistant.template;

import java.util.List;

public record AssembleResult(
        String templateId,
        boolean applied,
        List<String> warnings,
        String snapshotId,
        String applyRecordId,
        String renderedCode) {

    public AssembleResult {
        warnings = List.copyOf(warnings == null ? List.of() : warnings);
    }
}
