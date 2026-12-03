package com.dimension.codeassistant.memory;

import java.util.Map;

public record MemoryDiagnostics(
        Map<String, Integer> hitCounts,
        Map<String, Boolean> truncated,
        Map<String, String> degradedReasons,
        Map<String, String> versions,
        boolean recoveryAllowed) {

    public MemoryDiagnostics {
        hitCounts = Map.copyOf(hitCounts);
        truncated = Map.copyOf(truncated);
        degradedReasons = Map.copyOf(degradedReasons);
        versions = Map.copyOf(versions);
    }
}
