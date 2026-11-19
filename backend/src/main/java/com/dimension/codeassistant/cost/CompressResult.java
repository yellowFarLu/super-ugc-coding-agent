package com.dimension.codeassistant.cost;

import java.util.List;

/**
 * 压缩结果：overBudget=true 表示最后一段本身已超预算，调用方需决定是否继续。
 */
public record CompressResult(List<String> segments, int dropped, long estimatedTokens, boolean overBudget) {

    public CompressResult {
        segments = List.copyOf(segments == null ? List.of() : segments);
    }
}
