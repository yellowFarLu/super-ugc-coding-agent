package com.dimension.codeassistant.memory;

import java.util.List;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 短期记忆：按会话保存在真实 Redis 列表中，仅保留最近 MAX_ENTRIES 条。
 */
@Component
public class ShortTermMemory {

    private static final int MAX_ENTRIES = 20;
    private static final String KEY_PREFIX = "assistant:memory:short:";

    private final StringRedisTemplate redisTemplate;

    public ShortTermMemory(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public void append(String sessionId, String content) {
        String key = key(sessionId);
        redisTemplate.opsForList().rightPush(key, content);
        redisTemplate.opsForList().trim(key, -MAX_ENTRIES, -1);
    }

    public List<String> load(String sessionId) {
        List<String> values = redisTemplate.opsForList().range(key(sessionId), 0, -1);
        return values == null ? List.of() : List.copyOf(values);
    }

    public void clear(String sessionId) {
        redisTemplate.delete(key(sessionId));
    }

    private String key(String sessionId) {
        return KEY_PREFIX + sessionId;
    }
}
