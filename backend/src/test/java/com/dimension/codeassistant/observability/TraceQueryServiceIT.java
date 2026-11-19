package com.dimension.codeassistant.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 真实 MySQL 验证按会话召回执行路径、顺序与工具调用链。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
@AutoConfigureMockMvc
class TraceQueryServiceIT {

    @Autowired
    private TraceQueryService traceQueryService;

    @Autowired
    private EventRepository eventRepository;

    @Autowired
    private MockMvc mockMvc;

    @BeforeEach
    void reset() {
        eventRepository.deleteAll();
    }

    @Test
    void steps_are_ordered_and_tool_calls_are_extracted() {
        save("e1", "trace-1", "s-trace", "t1", "ASK", "chat", "OK", 10);
        save("e2", "trace-1", "s-trace", "t1", "MODEL_OUTPUT", "chat", "OK", 20);
        save("e3", "trace-1", "s-trace", "t1", "ADOPT", "apply_patch", "OK", 30);

        ExecutionTrace trace = traceQueryService.query("s-trace");

        assertThat(trace.steps()).extracting(ExecutionTrace.TraceStep::stage)
                .containsExactly("ASK", "MODEL_OUTPUT", "ADOPT");
        assertThat(trace.toolCalls()).hasSize(1);
        assertThat(trace.toolCalls().get(0).tool()).isEqualTo("apply_patch");
        assertThat(trace.totalDurationMs()).isEqualTo(60);
    }

    @Test
    void endpoint_returns_trace_and_404_for_unknown_session() throws Exception {
        save("e4", "trace-2", "s-http", "t1", "ASK", "chat", "OK", 5);

        mockMvc.perform(get("/admin/traces/s-http"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.steps[0].stage").value("ASK"));

        mockMvc.perform(get("/admin/traces/missing"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("TRACE_NOT_FOUND"));
    }

    private void save(String id, String traceId, String sessionId, String turnId,
                      String stage, String method, String result, long durationMs) {
        eventRepository.saveIfAbsent(new TraceEvent(
                id, traceId, sessionId, turnId, stage, method, "in", "out", durationMs, result, null));
    }
}
