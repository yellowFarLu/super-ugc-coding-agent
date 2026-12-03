package com.dimension.codeassistant.memory;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * 短期记忆：旧接口按会话保存字符串，新接口按用户和会话保存完整结构化轮次。
 */
@Component
public class ShortTermMemory implements ShortTermTurnStore {

    private static final int MAX_ENTRIES = 20;
    private static final String KEY_PREFIX = "assistant:memory:short:";
    private static final String TURN_KEY_PREFIX = "assistant:memory:short:turns:";
    private static final DefaultRedisScript<Long> APPEND_TURN_SCRIPT = new DefaultRedisScript<>("""
            redis.call('RPUSH', KEYS[1], ARGV[1])
            redis.call('LTRIM', KEYS[1], -tonumber(ARGV[2]), -1)
            redis.call('EXPIRE', KEYS[1], ARGV[3])
            return 1
            """, Long.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final long ttlSeconds;
    private final int maxTurns;

    public ShortTermMemory(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            @Value("${assistant.memory.short-term.ttl-seconds:86400}") long ttlSeconds,
            @Value("${assistant.memory.short-term.max-turns:20}") int maxTurns) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.ttlSeconds = ttlSeconds;
        this.maxTurns = maxTurns;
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

    @Override
    public void appendTurn(String userId, String sessionId, ShortTermTurn turn) {
        redisTemplate.execute(
                APPEND_TURN_SCRIPT,
                List.of(turnKey(userId, sessionId)),
                writeJson(turn),
                Integer.toString(maxTurns),
                Long.toString(ttlSeconds));
    }

    @Override
    public List<ShortTermTurn> loadTurns(String userId, String sessionId) {
        List<String> values = redisTemplate.opsForList().range(turnKey(userId, sessionId), 0, -1);
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<ShortTermTurn> turns = new ArrayList<>(values.size());
        for (String value : values) {
            turns.add(readJson(value));
        }
        return List.copyOf(turns);
    }

    @Override
    public void clear(String userId, String sessionId) {
        redisTemplate.delete(turnKey(userId, sessionId));
    }

    private String writeJson(ShortTermTurn turn) {
        try {
            return objectMapper.writeValueAsString(turn);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot serialize short-term turn", ex);
        }
    }

    private ShortTermTurn readJson(String value) {
        try {
            return objectMapper.readValue(value, ShortTermTurn.class);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot parse short-term turn", ex);
        }
    }

    private String key(String sessionId) {
        return KEY_PREFIX + sessionId;
    }

    private String turnKey(String userId, String sessionId) {
        return TURN_KEY_PREFIX + userId + ":" + sessionId;
    }
}
