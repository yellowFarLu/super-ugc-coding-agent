package com.dimension.codeassistant.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.observability.AsyncEventWriter;
import com.dimension.codeassistant.observability.EventRepository;
import com.dimension.codeassistant.observability.TraceEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * 真实链路（未配置模型密钥 → 503）验证埋点顺序与会话绑定，不使用任何桩模型。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password=",
        "assistant.model.api-key="
})
class ChatEventSequenceTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private AsyncEventWriter writer;

    @Autowired
    private EventRepository repository;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
    }

    @Test
    void failed_model_call_still_records_ordered_events_with_same_trace_and_turn() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Trace-Id", "trace-seq");
        headers.add("X-Session-Id", "session-1");
        HttpEntity<Map<String, String>> request = new HttpEntity<>(
                Map.of("sessionId", "session-1", "message", "请用 2.0 版本在对话界面写一段代码"), headers);

        ResponseEntity<Map> response = restTemplate.postForEntity("/api/chat", request, Map.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).containsEntry("error", "MODEL_NOT_CONFIGURED");

        writer.flush(Duration.ofSeconds(5));
        List<TraceEvent> events = repository.findByTraceId("trace-seq");

        assertThat(events).extracting(TraceEvent::stage).containsExactly("ASK", "SCOPE_GUARD", "MODEL_OUTPUT");
        assertThat(events).extracting(TraceEvent::sessionId).containsOnly("session-1");
        assertThat(events).extracting(TraceEvent::turnId).containsOnly(events.getFirst().turnId());
        assertThat(events.get(1).result()).isEqualTo("OK");
        assertThat(events.get(2).result()).isEqualTo("ERROR");
        assertThat(events.get(2).errorCode()).isEqualTo("MODEL_NOT_CONFIGURED");
    }

    @Test
    void out_of_scope_question_is_refused_without_model_call() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Trace-Id", "trace-scope");
        headers.add("X-Session-Id", "session-scope");
        HttpEntity<Map<String, String>> request = new HttpEntity<>(
                Map.of("sessionId", "session-scope", "message", "今天天气怎么样"), headers);

        ResponseEntity<Map> response = restTemplate.postForEntity("/api/chat", request, Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat((String) response.getBody().get("content")).contains("不在我的能力范围内");
        assertThat((List<?>) response.getBody().get("codeBlocks")).isEmpty();

        writer.flush(Duration.ofSeconds(5));
        List<TraceEvent> events = repository.findByTraceId("trace-scope");
        assertThat(events).extracting(TraceEvent::stage).containsExactly("ASK", "SCOPE_GUARD");
        assertThat(events.get(1).result()).isEqualTo("BLOCK");
        assertThat(events.get(1).errorCode()).isEqualTo("CHITCHAT");
    }

    @Test
    void clarification_answer_enriches_requirement_before_scope_and_model() {
        String sessionId = "session-enriched";
        HttpHeaders firstHeaders = new HttpHeaders();
        firstHeaders.add("X-Trace-Id", "trace-enrich-clarify");
        firstHeaders.add("X-Session-Id", sessionId);
        restTemplate.postForEntity("/api/chat", new HttpEntity<>(
                Map.of("sessionId", sessionId, "message", "帮我改一下"), firstHeaders), Map.class);

        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Trace-Id", "trace-enriched");
        headers.add("X-Session-Id", sessionId);
        ResponseEntity<Map> response = restTemplate.postForEntity("/api/chat", new HttpEntity<>(
                Map.of("sessionId", sessionId, "message", "2.0 修改角色"), headers), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        writer.flush(Duration.ofSeconds(5));
        assertThat(repository.findByTraceId("trace-enriched"))
                .extracting(TraceEvent::stage)
                .containsExactly("ASK", "REQUIREMENT_ENRICHED", "SCOPE_GUARD", "MODEL_OUTPUT");
    }

    @Test
    void mismatched_session_header_is_rejected_before_model_call() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Trace-Id", "trace-mismatch");
        headers.add("X-Session-Id", "session-header");
        HttpEntity<Map<String, String>> request = new HttpEntity<>(
                Map.of("sessionId", "session-body", "message", "hi"), headers);

        ResponseEntity<Map> response = restTemplate.postForEntity("/api/chat", request, Map.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        writer.flush(Duration.ofSeconds(5));
        assertThat(repository.findByTraceId("trace-mismatch")).isEmpty();
    }
}
