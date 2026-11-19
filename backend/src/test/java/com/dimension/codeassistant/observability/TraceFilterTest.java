package com.dimension.codeassistant.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
@AutoConfigureMockMvc
class TraceFilterTest {

    @Autowired
    private MockMvc mvc;

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void generates_trace_id_when_absent_and_clears_after() throws Exception {
        mvc.perform(get("/healthz"))
                .andExpect(status().isOk())
                .andExpect(header().exists(TraceContext.TRACE_HEADER));

        assertThat(MDC.get(TraceContext.TRACE_ID)).isNull();
        assertThat(MDC.get(TraceContext.SESSION_ID)).isNull();
    }

    @Test
    void propagates_provided_trace_and_session_ids() throws Exception {
        mvc.perform(get("/_test/trace-echo")
                        .header(TraceContext.TRACE_HEADER, "trace-abc")
                        .header(TraceContext.SESSION_HEADER, "session-123"))
                .andExpect(status().isOk())
                .andExpect(header().string(TraceContext.TRACE_HEADER, "trace-abc"))
                .andExpect(jsonPath("$.traceId").value("trace-abc"))
                .andExpect(jsonPath("$.sessionId").value("session-123"));
    }

    @Test
    void session_is_absent_when_header_missing() throws Exception {
        mvc.perform(get("/_test/trace-echo"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.traceId").isNotEmpty())
                .andExpect(jsonPath("$.sessionId").doesNotExist());
    }
}
