package com.dimension.codeassistant.cost;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 真实 Redis 验证缓存读写、TTL 失效、全量失效与命中统计。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class ToolResultCacheIT {

    @Autowired
    private ToolResultCache cache;

    @BeforeEach
    void reset() {
        cache.invalidateAll();
        cache.resetStats();
    }

    @Test
    void put_and_get_round_trip() {
        cache.put("knowledge:2.0:dialogue", "{\"chunks\":[]}", Duration.ofMinutes(5));

        assertThat(cache.get("knowledge:2.0:dialogue")).contains("{\"chunks\":[]}");
    }

    @Test
    void ttl_expiry_invalidates_entry() throws InterruptedException {
        cache.put("knowledge:ttl", "value", Duration.ofMillis(150));
        assertThat(cache.get("knowledge:ttl")).isPresent();

        Thread.sleep(400);

        assertThat(cache.get("knowledge:ttl")).isEmpty();
    }

    @Test
    void invalidate_all_clears_entries_and_tracks_hit_rate() {
        cache.put("a", "1", Duration.ofMinutes(5));
        cache.put("b", "2", Duration.ofMinutes(5));
        cache.get("a");
        cache.get("missing");

        assertThat(cache.stats().hits()).isEqualTo(1);
        assertThat(cache.stats().misses()).isEqualTo(1);
        assertThat(cache.stats().hitRate()).isEqualTo(0.5);

        cache.invalidateAll();

        assertThat(cache.get("a")).isEmpty();
        assertThat(cache.get("b")).isEmpty();
    }
}
