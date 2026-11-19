package com.dimension.codeassistant.cost;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 成本看板指标：只聚合真实 trace_event 与缓存计数；没有样本的指标显式输出 missing。
 */
@Service
public class CostMetricsService {

    private final JdbcTemplate jdbcTemplate;
    private final ToolResultCache cache;

    public CostMetricsService(JdbcTemplate jdbcTemplate, ToolResultCache cache) {
        this.jdbcTemplate = jdbcTemplate;
        this.cache = cache;
    }

    public CostMetrics metrics() {
        Long events = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM trace_event", Long.class);
        Long sessions = jdbcTemplate.queryForObject("SELECT COUNT(DISTINCT session_id) FROM trace_event", Long.class);
        long eventCount = events == null ? 0L : events;
        long sessionCount = sessions == null ? 0L : sessions;
        double avgSteps = sessionCount == 0 ? 0.0 : (double) eventCount / sessionCount;

        List<Long> durations = jdbcTemplate.queryForList(
                "SELECT duration_ms FROM trace_event ORDER BY duration_ms", Long.class);
        Long p95 = durations.isEmpty() ? null : durations.get(percentileIndex(durations.size()));

        ToolResultCache.CacheStats stats = cache.stats();
        return new CostMetrics(
                eventCount,
                sessionCount,
                avgSteps,
                p95,
                stats.hits(),
                stats.misses(),
                stats.hitRate(),
                "missing",
                "missing");
    }

    private int percentileIndex(int size) {
        int index = (int) Math.ceil(size * 0.95) - 1;
        return Math.max(0, Math.min(size - 1, index));
    }

    public record CostMetrics(
            long totalEvents,
            long sessions,
            double avgStepsPerTask,
            Long p95DurationMs,
            long cacheHits,
            long cacheMisses,
            double cacheHitRate,
            String tokenMetrics,
            String costMetrics) {
    }
}
