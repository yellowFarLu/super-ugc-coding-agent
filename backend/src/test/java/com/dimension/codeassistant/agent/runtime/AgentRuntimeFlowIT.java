package com.dimension.codeassistant.agent.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.dimension.codeassistant.agent.model.AgentAction;
import com.dimension.codeassistant.agent.model.AgentModelRequest;
import com.dimension.codeassistant.agent.model.AgentModelResponse;
import com.dimension.codeassistant.agent.task.AgentTask;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.memory.MemoryExtractionJobRepository;
import com.dimension.codeassistant.memory.ShortTermTurnStore;
import com.dimension.codeassistant.memory.history.HistoricalEvent;
import com.dimension.codeassistant.memory.history.HistoricalEventExtractionService;
import com.dimension.codeassistant.memory.history.HistoricalEventExtractionWorker;
import com.dimension.codeassistant.memory.history.HistoricalEventQuery;
import com.dimension.codeassistant.memory.history.HistoricalEventStore;
import com.dimension.codeassistant.orchestration.ModelClient;
import com.dimension.codeassistant.session.MessageRepository;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionRepository;
import com.dimension.codeassistant.session.SessionService;
import com.dimension.codeassistant.taskplan.TaskEvent;
import com.dimension.codeassistant.taskplan.TaskState;
import com.dimension.codeassistant.taskplan.TaskStateMachine;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class AgentRuntimeFlowIT {

    private static final String USER_ID = "runtime-flow-user";

    @Autowired
    private UnifiedAgentRuntime runtime;

    @Autowired
    private SessionService sessionService;

    @Autowired
    private SessionRepository sessionRepository;

    @Autowired
    private MessageRepository messageRepository;

    @Autowired
    private AgentTaskStore taskStore;

    @Autowired
    private ShortTermTurnStore turnStore;

    @Autowired
    private MemoryExtractionJobRepository memoryJobRepository;

    @Autowired
    private HistoricalEventExtractionService historicalExtractionService;

    @Autowired
    private HistoricalEventExtractionWorker historicalExtractionWorker;

    @Autowired
    private FlowModelClient modelClient;

    @Autowired
    private CapturingHistoricalEventStore historicalEventStore;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void reset() {
        for (String table : List.of("historical_event_job", "historical_event", "memory_extraction_job",
                "agent_handoff_node", "agent_handoff_data_ref", "agent_handoff_abandoned_path",
                "agent_handoff", "task_checkpoint", "agent_task_event", "agent_task_document",
                "agent_task", "agent_session_lock")) {
            jdbcTemplate.update("DELETE FROM " + table);
        }
        messageRepository.deleteAll();
        sessionRepository.deleteAll();
        Set<String> keys = redisTemplate.keys("assistant:memory:short:turns:" + USER_ID + ":*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
        modelClient.reset();
        historicalEventStore.reset();
    }

    @Test
    void completed_flow_persists_checkpoint_handoff_turn_and_jobs_before_async_history_extraction() {
        SessionRecord session = sessionService.create(USER_ID, "完整持久化");
        int oldTraceEvents = count("trace_event");
        modelClient.actions(finalResponse("完整最终回答"));
        RecordingSink sink = new RecordingSink();

        TaskResult result = runtime.start(new StartTask(session.sessionId(), "CHAT", "请完成 Lua 持久化任务",
                "script", null, "flow-project"), sink);

        assertThat(result.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(sink.names).contains("meta", "delta", "task", "done");
        assertThat(messageRepository.listBySession(session.sessionId())).hasSize(2);
        assertThat(turnStore.loadTurns(USER_ID, session.sessionId())).hasSize(1);
        assertThat(countWhere("memory_extraction_job", "session_id", session.sessionId())).isEqualTo(1);
        assertThat(countWhere("historical_event_job", "task_id", result.taskId())).isEqualTo(1);
        assertThat(count("trace_event")).isEqualTo(oldTraceEvents);
        Integer checkpointStep = jdbcTemplate.queryForObject(
                "SELECT step_index FROM task_checkpoint WHERE task_id = ? ORDER BY step_index DESC LIMIT 1",
                Integer.class, result.taskId());
        Integer handoffStep = jdbcTemplate.queryForObject(
                "SELECT checkpoint_step FROM agent_handoff WHERE task_id = ?", Integer.class, result.taskId());
        assertThat(handoffStep).isEqualTo(checkpointStep).isEqualTo(result.taskView().task().currentStep());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM historical_event_job WHERE task_id = ?", String.class, result.taskId()))
                .isEqualTo("PENDING");
        assertThat(historicalEventStore.parents).isEmpty();

        modelClient.text(extractionJson("可复用反思"));
        historicalExtractionWorker.processDueJobs();

        assertThat(historicalEventStore.parents).singleElement().satisfies(parent -> {
            assertThat(parent.taskId()).isEqualTo(result.taskId());
            assertThat(parent.goal()).isEqualTo("提炼目标");
            assertThat(parent.reflection()).isEqualTo("可复用反思");
            assertThat(parent.executionSummary()).doesNotContain("请完成 Lua 持久化任务");
        });
        assertThat(historicalEventStore.children).singleElement()
                .extracting(HistoricalEvent::executionSummary).isEqualTo("提炼步骤摘要");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM historical_event_job WHERE task_id = ?", String.class, result.taskId()))
                .isEqualTo("SUCCEEDED");
        assertThat(taskStore.getOwned(result.taskId(), session.sessionId()).state()).isEqualTo(TaskState.COMPLETED);
    }

    @Test
    void extraction_failure_retries_job_without_changing_completed_task() {
        SessionRecord session = sessionService.create(USER_ID, "提炼降级");
        modelClient.actions(finalResponse("已完成"));
        TaskResult result = runtime.start(new StartTask(session.sessionId(), "CHAT", "请完成 Lua 降级任务",
                "script", null, "flow-project"), new RecordingSink());
        historicalEventStore.failSave = true;
        modelClient.text(extractionJson("失败不影响终态"));

        historicalExtractionWorker.processDueJobs();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM historical_event_job WHERE task_id = ?", String.class, result.taskId()))
                .isEqualTo("PENDING");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT attempts FROM historical_event_job WHERE task_id = ?", Integer.class, result.taskId()))
                .isEqualTo(1);
        assertThat(taskStore.getOwned(result.taskId(), session.sessionId()).state()).isEqualTo(TaskState.COMPLETED);
    }

    @Test
    void failed_task_without_reusable_experience_is_not_saved() {
        SessionRecord session = sessionService.create(USER_ID, "失败任务");
        AgentTask created = taskStore.create("flow-failed-task", session.sessionId(), USER_ID, "CHAT", "失败需求");
        taskStore.transition(created.taskId(), TaskEvent.START, null, 0);
        AgentTask running = taskStore.getOwned(created.taskId(), session.sessionId());
        assertThat(TaskStateMachine.transition(running.state(), TaskEvent.FAIL)).isEqualTo(TaskState.FAILED);
        taskStore.transition(created.taskId(), TaskEvent.FAIL, null, 0);
        historicalExtractionService.enqueue(created.taskId(), USER_ID, session.sessionId(), "flow-project");
        modelClient.text(extractionJson(""));

        historicalExtractionWorker.processDueJobs();

        assertThat(historicalEventStore.parents).isEmpty();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM historical_event_job WHERE task_id = ?", String.class, created.taskId()))
                .isEqualTo("SUCCEEDED");
        assertThat(taskStore.getOwned(created.taskId(), session.sessionId()).state()).isEqualTo(TaskState.FAILED);
    }

    private int count(String table) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }

    private int countWhere(String table, String column, String value) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE " + column + " = ?", Integer.class, value);
        return count == null ? 0 : count;
    }

    private static AgentModelResponse finalResponse(String content) {
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.FINAL_RESPONSE,
                null, null, content)), null);
    }

    private static String extractionJson(String reflection) {
        return """
                {"goal":"提炼目标","decisions":"提炼决策","executionSummary":"提炼执行摘要",
                "outcome":"提炼结果","reflection":"%s","childSummaries":["提炼步骤摘要"]}
                """.formatted(reflection);
    }

    @TestConfiguration
    static class FlowConfiguration {
        @Bean
        @Primary
        FlowModelClient flowModelClient() {
            return new FlowModelClient();
        }

        @Bean
        @Primary
        CapturingHistoricalEventStore capturingHistoricalEventStore() {
            return new CapturingHistoricalEventStore();
        }
    }

    static class FlowModelClient implements ModelClient {
        private final Queue<AgentModelResponse> actions = new ArrayDeque<>();
        private final Queue<String> texts = new ArrayDeque<>();

        void actions(AgentModelResponse response) {
            actions.add(response);
        }

        void text(String text) {
            texts.add(text);
        }

        void reset() {
            actions.clear();
            texts.clear();
        }

        @Override
        public AgentModelResponse completeActions(AgentModelRequest request) {
            AgentModelResponse response = actions.poll();
            if (response == null) {
                throw new AssertionError("no scripted action response");
            }
            return response;
        }

        @Override
        public Completion complete(String prompt, String imageDataUrl) {
            return new Completion(texts.isEmpty() ? "{\"memories\":[]}" : texts.poll(),
                    new Usage(1L, 1L, 2L, BigDecimal.ZERO));
        }

        @Override
        public Completion complete(String prompt) {
            return complete(prompt, null);
        }
    }

    static class CapturingHistoricalEventStore implements HistoricalEventStore {
        private final List<HistoricalEvent> parents = new ArrayList<>();
        private final List<HistoricalEvent> children = new ArrayList<>();
        private boolean failSave;

        void reset() {
            parents.clear();
            children.clear();
            failSave = false;
        }

        @Override
        public void saveParentWithChildren(HistoricalEvent parent, List<HistoricalEvent> eventChildren,
                                           List<float[]> childVectors) {
            if (failSave) {
                throw new IllegalStateException("index unavailable");
            }
            parents.add(parent);
            children.addAll(eventChildren);
        }

        @Override
        public List<HistoricalEvent> search(HistoricalEventQuery query) {
            return List.of();
        }

        @Override
        public boolean deactivate(String eventId, String userId) {
            return false;
        }
    }

    static class RecordingSink implements ResponseSink {
        private final List<String> names = new ArrayList<>();

        @Override
        public boolean emit(String eventName, Object payload) {
            names.add(eventName);
            return true;
        }
    }
}
