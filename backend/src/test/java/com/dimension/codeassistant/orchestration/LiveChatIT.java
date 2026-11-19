package com.dimension.codeassistant.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.observability.AsyncEventWriter;
import com.dimension.codeassistant.observability.EventRepository;
import com.dimension.codeassistant.observability.TraceEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * 真实 LLM 冒烟：仅在提供 DASHSCOPE_API_KEY 时运行（产生真实调用费用）。
 * 验证 ASK → MODEL_OUTPUT → CODE_BLOCK 全序列与单一 traceId。
 */
@EnabledIfEnvironmentVariable(named = "DASHSCOPE_API_KEY", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class LiveChatIT {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private AsyncEventWriter writer;

    @Autowired
    private EventRepository repository;

    @Test
    void real_model_call_produces_ordered_ask_model_code_events() {
        repository.deleteAll();

        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Trace-Id", "trace-live");
        headers.add("X-Session-Id", "session-live");
        HttpEntity<Map<String, String>> request = new HttpEntity<>(Map.of(
                "sessionId", "session-live",
                "message", "请只输出一个 lua 代码块，内容为 print('hello')，不要输出任何解释文字。"), headers);

        ResponseEntity<Map> response = restTemplate.postForEntity("/api/chat", request, Map.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat((List<?>) response.getBody().get("codeBlocks")).isNotEmpty();

        writer.flush(Duration.ofSeconds(10));
        List<TraceEvent> events = repository.findByTraceId("trace-live");
        assertThat(events).extracting(TraceEvent::stage)
                .contains("ASK", "MODEL_OUTPUT", "CODE_BLOCK");
        assertThat(events).extracting(TraceEvent::traceId).containsOnly("trace-live");
        assertThat(events).filteredOn(e -> "MODEL_OUTPUT".equals(e.stage()))
                .allSatisfy(e -> assertThat(e.result()).isEqualTo("OK"));
    }
}
