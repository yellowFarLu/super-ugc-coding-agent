package com.dimension.codeassistant.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.agent.runtime.TaskCheckpointService;
import com.dimension.codeassistant.agent.task.AgentTask;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.agent.task.WaitReason;
import com.dimension.codeassistant.observability.AsyncEventWriter;
import com.dimension.codeassistant.observability.EventRepository;
import com.dimension.codeassistant.observability.TraceEvent;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionRepository;
import com.dimension.codeassistant.taskplan.TaskEvent;
import com.dimension.codeassistant.taskplan.TaskState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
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

    @Autowired
    private AgentTaskStore taskStore;

    @Autowired
    private TaskCheckpointService checkpointService;

    @Autowired
    private SessionRepository sessionRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static final List<String> TEST_SESSIONS =
            List.of("session-1", "session-scope", "session-enriched");

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        TEST_SESSIONS.forEach(this::deleteAgentTasks);
    }

    private void deleteAgentTasks(String sessionId) {
        List<String> taskIds = jdbcTemplate.queryForList(
                "SELECT task_id FROM agent_task WHERE session_id = ?", String.class, sessionId);
        for (String taskId : taskIds) {
            jdbcTemplate.update("DELETE FROM task_checkpoint WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM agent_handoff_node WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM agent_handoff_data_ref WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM agent_handoff_abandoned_path WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM agent_handoff WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM agent_task_event WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM agent_task_document WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM agent_write_step WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM agent_task WHERE task_id = ?", taskId);
        }
        jdbcTemplate.update("DELETE FROM agent_session_lock WHERE session_id = ?", sessionId);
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
    void clarification_answer_resumes_existing_task_without_string_concatenation() {
        // 新语义：等待追问时的下一条消息是 AnswerQuestion，复用同一任务；不再把追问与回答字符串拼进需求。
        String sessionId = "session-enriched";
        String userId = "enriched-user";
        if (sessionRepository.find(sessionId).isEmpty()) {
            sessionRepository.insert(new SessionRecord(sessionId, userId, "澄清", "ACTIVE",
                    Instant.now(), Instant.now()));
        }
        String taskId = "enriched-task";
        taskStore.create(taskId, sessionId, userId, "CHAT", "帮我改一下");
        taskStore.transition(taskId, TaskEvent.START, null, 0);
        taskStore.transition(taskId, TaskEvent.CLARIFY, WaitReason.QUESTION, 0);
        checkpointService.save(taskStore.getOwned(taskId, sessionId), 0, TaskState.WAITING_CONFIRM,
                new TaskCheckpointService.RuntimeCheckpoint("帮我改一下", "帮我改一下", "seed-turn",
                        null, null, null, null, List.of(), "目标平台版本是什么？", List.of(), 1, 0, 0,
                        List.of(new TaskCheckpointService.CompletedAction(0, "ASK_USER", "等待用户回答")),
                        null, List.of()),
                "目标平台版本是什么？");

        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Trace-Id", "trace-enriched");
        headers.add("X-Session-Id", sessionId);
        ResponseEntity<Map> response = restTemplate.postForEntity("/api/chat", new HttpEntity<>(
                Map.of("sessionId", sessionId, "message", "2.0 修改角色"), headers), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        writer.flush(Duration.ofSeconds(5));
        assertThat(repository.findByTraceId("trace-enriched"))
                .extracting(TraceEvent::stage)
                .containsExactly("ASK", "SCOPE_GUARD", "MODEL_OUTPUT");
        assertThat(taskStore.findActive(sessionId)).get()
                .extracting(AgentTask::taskId).isEqualTo(taskId);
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
