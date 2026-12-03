package com.dimension.codeassistant.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 真实 Redis 验证结构化短期轮次的裁剪、隔离、TTL 与旧接口兼容。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class ShortTermMemoryIT {

    @Autowired
    private ShortTermTurnStore turnStore;

    @Autowired
    private ShortTermMemory shortTermMemory;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @BeforeEach
    @AfterEach
    void reset() {
        clearTurns("trim-user", "trim-session");
        clearTurns("isolation-user-a", "shared-session");
        clearTurns("isolation-user-b", "shared-session");
        clearTurns("isolation-user-a", "other-session");
        clearTurns("tools-user", "tools-session");
        clearTurns("legacy-user", "legacy-session");
        shortTermMemory.clear("legacy-session");
    }

    @Test
    void keeps_latest_twenty_complete_turns_in_chronological_order() {
        for (int index = 1; index <= 21; index++) {
            turnStore.appendTurn("trim-user", "trim-session", turn(index));
        }

        List<ShortTermTurn> turns = turnStore.loadTurns("trim-user", "trim-session");

        assertThat(turns).hasSize(20);
        assertThat(turns).extracting(ShortTermTurn::turnId)
                .containsExactly(IntStream.rangeClosed(2, 21)
                        .mapToObj(index -> "turn-" + index)
                        .toArray(String[]::new));
        assertThat(turns).allSatisfy(turn -> {
            int index = Integer.parseInt(turn.turnId().substring("turn-".length()));
            assertThat(turn.userContent()).isEqualTo("user-" + index);
            assertThat(turn.assistantContent()).isEqualTo("assistant-" + index);
        });
    }

    @Test
    void isolates_users_and_sessions_and_refreshes_twenty_four_hour_ttl() {
        turnStore.appendTurn("isolation-user-a", "shared-session", turn(1));
        turnStore.appendTurn("isolation-user-b", "shared-session", turn(2));
        turnStore.appendTurn("isolation-user-a", "other-session", turn(3));

        assertThat(turnStore.loadTurns("isolation-user-a", "shared-session"))
                .extracting(ShortTermTurn::turnId).containsExactly("turn-1");
        assertThat(turnStore.loadTurns("isolation-user-b", "shared-session"))
                .extracting(ShortTermTurn::turnId).containsExactly("turn-2");
        assertThat(turnStore.loadTurns("isolation-user-a", "other-session"))
                .extracting(ShortTermTurn::turnId).containsExactly("turn-3");
        assertThat(turnStore.loadTurns("missing-user", "missing-session")).isEmpty();

        String key = turnKey("isolation-user-a", "shared-session");
        assertThat(redisTemplate.getExpire(key, TimeUnit.SECONDS)).isBetween(86390L, 86400L);
        redisTemplate.expire(key, Duration.ofSeconds(30));
        assertThat(redisTemplate.getExpire(key, TimeUnit.SECONDS)).isLessThanOrEqualTo(30L);

        turnStore.appendTurn("isolation-user-a", "shared-session", turn(4));

        assertThat(turnStore.loadTurns("isolation-user-a", "shared-session"))
                .extracting(ShortTermTurn::turnId).containsExactly("turn-1", "turn-4");
        assertThat(redisTemplate.getExpire(key, TimeUnit.SECONDS)).isBetween(86390L, 86400L);
    }

    @Test
    void stores_tool_iterations_inside_one_turn_and_round_trips_optional_metadata() {
        ShortTermTurn withMetadata = new ShortTermTurn(
                "turn-with-tools", "task-tools", "生成页面", "页面已生成",
                Instant.parse("2026-11-27T06:00:00Z"), 7,
                List.of("检索页面规范", "读取当前文档", "调用生成工具", "校验生成结果", "写入文档", "记录完成事件"));
        ShortTermTurn withoutMetadata = new ShortTermTurn(
                "turn-without-tools", "task-plain", "你好", "你好，请描述需求",
                Instant.parse("2026-11-27T06:01:00Z"), null, List.of());

        turnStore.appendTurn("tools-user", "tools-session", withMetadata);
        turnStore.appendTurn("tools-user", "tools-session", withoutMetadata);

        assertThat(turnStore.loadTurns("tools-user", "tools-session"))
                .containsExactly(withMetadata, withoutMetadata);
        assertThat(turnStore.loadTurns("tools-user", "tools-session")).hasSize(2);
    }

    @Test
    void structured_turns_do_not_mix_with_or_clear_legacy_strings() {
        shortTermMemory.append("legacy-session", "旧字符串记忆");
        turnStore.appendTurn("legacy-user", "legacy-session", turn(9));

        assertThat(turnStore.loadTurns("legacy-user", "legacy-session"))
                .extracting(ShortTermTurn::turnId).containsExactly("turn-9");
        assertThat(shortTermMemory.load("legacy-session")).containsExactly("旧字符串记忆");

        turnStore.clear("legacy-user", "legacy-session");

        assertThat(turnStore.loadTurns("legacy-user", "legacy-session")).isEmpty();
        assertThat(shortTermMemory.load("legacy-session")).containsExactly("旧字符串记忆");
    }

    private void clearTurns(String userId, String sessionId) {
        turnStore.clear(userId, sessionId);
    }

    private String turnKey(String userId, String sessionId) {
        return "assistant:memory:short:turns:" + userId + ":" + sessionId;
    }

    private ShortTermTurn turn(int index) {
        return new ShortTermTurn(
                "turn-" + index,
                "task-" + index,
                "user-" + index,
                "assistant-" + index,
                Instant.parse("2026-11-27T05:00:00Z").plusSeconds(index),
                null,
                List.of());
    }
}
