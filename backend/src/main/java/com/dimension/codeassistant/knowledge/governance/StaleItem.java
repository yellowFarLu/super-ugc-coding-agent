package com.dimension.codeassistant.knowledge.governance;

import java.time.Instant;

/**
 * Task 5：疑似过期知识项（只读视图）。
 * <p>
 * 来自 wiki-Agent {@code GET /api/metrics/aggregation} 的 {@code staleKnowledge} 列表，
 * 字段与 {@code MetricsAggregationJob.StaleKnowledge} 一一对应；{@code staleScore} 越低越疑似过期。
 */
public record StaleItem(
        String chunkId,
        String docId,
        String domainTag,
        String subDomainTag,
        String createdBy,
        Instant createdAt,
        long recentRetrievals,
        double staleScore) {
}
