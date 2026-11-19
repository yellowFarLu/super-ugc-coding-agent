package com.dimension.codeassistant.cost;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import org.springframework.stereotype.Component;

/**
 * 上下文压缩：保留静态前缀与最近对话，丢弃中间历史。
 * token 估算按 4 字符 ≈ 1 token，仅用于预算控制。
 */
@Component
public class ContextCompressor {

    public CompressResult compress(List<String> segments, long maxTokens) {
        long total = estimate(segments);
        if (total <= maxTokens) {
            return new CompressResult(segments, 0, total, false);
        }
        if (segments.isEmpty()) {
            return new CompressResult(List.of(), 0, 0L, false);
        }

        String staticPrefix = segments.get(0);
        long staticTokens = estimate(staticPrefix);
        List<String> kept = new ArrayList<>();
        kept.add(staticPrefix);
        Deque<String> tail = new ArrayDeque<>();
        long used = staticTokens;
        boolean overBudget = staticTokens > maxTokens;

        for (int i = segments.size() - 1; i >= 1; i--) {
            String segment = segments.get(i);
            long tokens = estimate(segment);
            if (used + tokens <= maxTokens) {
                tail.addFirst(segment);
                used += tokens;
            }
        }
        kept.addAll(tail);
        if (kept.size() == 1 && segments.size() > 1) {
            String last = segments.get(segments.size() - 1);
            kept.add(last);
            used += estimate(last);
            overBudget = used > maxTokens;
        }
        int dropped = segments.size() - kept.size();
        return new CompressResult(kept, dropped, used, overBudget);
    }

    public long estimate(List<String> segments) {
        long total = 0L;
        for (String segment : segments) {
            total += estimate(segment);
        }
        return total;
    }

    public long estimate(String text) {
        if (text == null || text.isEmpty()) {
            return 0L;
        }
        return Math.max(1L, text.length() / 4L);
    }
}
