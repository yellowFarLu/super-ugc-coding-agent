package com.dimension.codeassistant.knowledge.governance;

import java.util.List;

/**
 * Task 5：治理列表统一包装。
 * <p>
 * {@code degraded=true} 表示 wiki-Agent 不可达/超时/非 2xx/解析失败，此时 {@code items} 为空，
 * 调用方不得把空列表误读为"无冲突/无过期"——须看 {@code degraded} 区分"真的空"与"取数失败"。
 */
public record GovernanceItems<T>(List<T> items, boolean degraded, String note) {

    public static <T> GovernanceItems<T> of(List<T> items) {
        return new GovernanceItems<>(List.copyOf(items), false, null);
    }

    public static <T> GovernanceItems<T> degraded(String note) {
        return new GovernanceItems<>(List.of(), true, note);
    }
}
