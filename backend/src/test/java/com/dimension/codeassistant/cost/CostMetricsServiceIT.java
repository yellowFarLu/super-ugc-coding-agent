package com.dimension.codeassistant.cost;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;

import com.dimension.codeassistant.observability.EventRepository;
import com.dimension.codeassistant.observability.TraceEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 真实 MySQL + Redis 验证成本看板事件、Token 与估算成本聚合。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
@AutoConfigureMockMvc
class CostMetricsServiceIT {

    @Autowired
    private CostMetricsService metricsService;

    @Autowired
    private EventRepository eventRepository;

    @Autowired
    private ToolResultCache cache;

    @Autowired
    private MockMvc mockMvc;

    @BeforeEach
    void reset() {
        eventRepository.deleteAll();
        cache.invalidateAll();
        cache.resetStats();
    }

    @Test
    void aggregates_real_events_token_usage_and_estimated_cost() throws Exception {
        eventRepository.saveIfAbsent(new TraceEvent(
                "c1", "tr1", "s1", "t1", "ASK", "chat", "in", "out", 10, "OK", null));
        eventRepository.saveIfAbsent(new TraceEvent(
                "c2", "tr1", "s1", "t1", "MODEL_OUTPUT", "chat", "in", "out", 90, "OK", null,
                100L, 50L, 150L, new BigDecimal("0.000180000000")));
        eventRepository.saveIfAbsent(new TraceEvent(
                "c3", "tr2", "s2", "t2", "ASK", "chat", "in", "out", 200, "OK", null));
        cache.put("k", "v", java.time.Duration.ofMinutes(1));
        cache.get("k");
        cache.get("absent");

        CostMetricsService.CostMetrics metrics = metricsService.metrics();

        assertThat(metrics.totalEvents()).isEqualTo(3);
        assertThat(metrics.sessions()).isEqualTo(2);
        assertThat(metrics.avgStepsPerTask()).isEqualTo(1.5);
        assertThat(metrics.p95DurationMs()).isEqualTo(200L);
        assertThat(metrics.cacheHits()).isEqualTo(1);
        assertThat(metrics.tokenMetrics()).isEqualTo("输入 100 · 输出 50 · 总计 150");
        assertThat(metrics.costMetrics()).isEqualTo("¥0.00018（估算）");

        mockMvc.perform(get("/admin/cost/metrics"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEvents").value(3))
                .andExpect(jsonPath("$.tokenMetrics").value("输入 100 · 输出 50 · 总计 150"))
                .andExpect(jsonPath("$.costMetrics").value("¥0.00018（估算）"));
    }
}
