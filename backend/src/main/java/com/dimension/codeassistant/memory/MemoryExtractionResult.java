package com.dimension.codeassistant.memory;

import java.util.List;

public record MemoryExtractionResult(List<Entry> memories) {

    public MemoryExtractionResult {
        if (memories == null) {
            throw new IllegalArgumentException("memories is required");
        }
    }

    public record Entry(String category, String name, String content) {
    }
}
