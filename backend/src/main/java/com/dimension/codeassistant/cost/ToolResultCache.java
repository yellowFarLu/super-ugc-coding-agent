package com.dimension.codeassistant.cost;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 工具结果缓存（真实 Redis）。知识变更时调用 invalidateAll 触发失效。
 * 命中/未命中计数用于成本看板。
 */
@Component
public class ToolResultCache {

    private static final String ENTRY_PREFIX = "assistant:toolcache:entry:";
    private static final String HITS_KEY = "assistant:toolcache:stats:hits";
    private static final String MISSES_KEY = "assistant:toolcache:stats:misses";

    private final StringRedisTemplate redisTemplate;

    public ToolResultCache(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public Optional<String> get(String key) {
        String value = redisTemplate.opsForValue().get(ENTRY_PREFIX + key);
        if (value == null) {
            redisTemplate.opsForValue().increment(MISSES_KEY);
            return Optional.empty();
        }
        redisTemplate.opsForValue().increment(HITS_KEY);
        return Optional.of(value);
    }

    public void put(String key, String value, Duration ttl) {
        redisTemplate.opsForValue().set(ENTRY_PREFIX + key, value, ttl);
    }

    public void invalidateAll() {
        Set<String> keys = redisTemplate.keys(ENTRY_PREFIX + "*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
    }

    public CacheStats stats() {
        return new CacheStats(readCounter(HITS_KEY), readCounter(MISSES_KEY));
    }

    public void resetStats() {
        redisTemplate.delete(List.of(HITS_KEY, MISSES_KEY));
    }

    private long readCounter(String key) {
        String value = redisTemplate.opsForValue().get(key);
        if (value == null) {
            return 0L;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    public record CacheStats(long hits, long misses) {
        public double hitRate() {
            long total = hits + misses;
            return total == 0 ? 0.0 : (double) hits / total;
        }
    }
}
