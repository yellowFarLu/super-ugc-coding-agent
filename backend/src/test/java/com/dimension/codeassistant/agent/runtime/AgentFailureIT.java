package com.dimension.codeassistant.agent.runtime;

import static com.dimension.codeassistant.agent.runtime.AgentRuntimeHarness.finalResponse;
import static com.dimension.codeassistant.agent.runtime.AgentRuntimeHarness.knowledgeAction;
import static com.dimension.codeassistant.agent.runtime.AgentRuntimeHarness.knowledgeResult;
import static com.dimension.codeassistant.agent.runtime.AgentRuntimeHarness.markdown;
import static com.dimension.codeassistant.agent.runtime.AgentRuntimeHarness.presentResponse;
import static com.dimension.codeassistant.agent.runtime.AgentRuntimeHarness.source;
import static com.dimension.codeassistant.agent.runtime.AgentRuntimeHarness.start;
import static com.dimension.codeassistant.agent.runtime.AgentRuntimeHarness.tool;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.dimension.codeassistant.agent.task.AgentTaskEvent;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.memory.handoff.HandoffStore;
import com.dimension.codeassistant.taskplan.CheckpointStore;
import com.dimension.codeassistant.knowledge.KnowledgeResult;
import com.dimension.codeassistant.knowledge.KnowledgeToolProvider;
import com.dimension.codeassistant.memory.ShortTermTurnStore;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.orchestration.ModelUnavailableException;
import com.dimension.codeassistant.session.MessageRepository;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionRepository;
import com.dimension.codeassistant.session.SessionService;
import com.dimension.codeassistant.taskplan.TaskState;
import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * Task 14：故障降级与资源控制。断言普通问答在 wiki/模型/Redis/Milvus/检查点/工具超时/重复请求等故障下
 * 按规格降级（不崩、给明确提示），副作用恢复在交接/检查点不可信时被禁止，失败路径存了带错误码的可诊断事件。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
@Import(AgentRuntimeHarness.HarnessConfig.class)
class AgentFailureIT {

    private static final String USER_ID = "fail-user";
    private static final String PROJECT_ID = "fail-project";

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
    @MockitoSpyBean
    private ShortTermTurnStore shortTermTurnStore;
    @Autowired
    private ToolRegistry toolRegistry;
    @Autowired
    private AgentRuntimeHarness.ScriptedModelClient modelClient;
    @Autowired
    private AgentRuntimeHarness.RecordingWriteTool writeTool;
    @Autowired
    private AgentRuntimeHarness.InMemoryHistoricalEventStore historicalEventStore;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    private KnowledgeToolProvider knowledgeToolProvider;
    @MockitoSpyBean
    private HandoffStore handoffStore;
    @MockitoSpyBean
    private CheckpointStore checkpointStore;

    private SessionRecord session;

    @BeforeEach
    void setUp() {
        reset(knowledgeToolProvider, handoffStore, checkpointStore, shortTermTurnStore);
        for (String table : List.of("historical_event_job", "memory_extraction_job",
                "agent_write_step", "agent_handoff_node", "agent_handoff_data_ref",
                "agent_handoff_abandoned_path", "agent_handoff", "task_checkpoint",
                "agent_task_event", "agent_task_document", "agent_task", "agent_session_lock")) {
            jdbcTemplate.update("DELETE FROM " + table);
        }
        messageRepository.deleteAll();
        sessionRepository.deleteAll();
        Set<String> keys = redisTemplate.keys("assistant:memory:short:turns:" + USER_ID + ":*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
        modelClient.reset();
        writeTool.reset();
        historicalEventStore.reset();
        session = sessionService.create(USER_ID, "故障降级任务");
        toolRegistry.register(ToolDefinition.of(writeTool.name(), ToolPermission.WRITE).allowFor(USER_ID));
    }

    @AfterEach
    void tearDown() {
        TraceContext.clear();
    }

    @Test
    void model_failure_suspends_with_error_event_and_clear_user_prompt() {
        TraceContext.bind("trace-fail-model", session.sessionId());
        modelClient.failures(new ModelUnavailableException("MODEL_OVERLOADED", "overloaded", null));

        TaskResult result = runtime.start(start(session, "写代码", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(result.state()).isEqualTo(TaskState.SUSPENDED);
        assertThat(result.content()).contains("MODEL_OVERLOADED");

        List<AgentTaskEvent> events = taskStore.events(result.taskId());
        assertThat(events).extracting(AgentTaskEvent::type).contains("ERROR", "SUSPEND");
        AgentTaskEvent error = events.stream().filter(e -> "ERROR".equals(e.type())).findFirst().orElseThrow();
        assertThat(error.errorCode()).isEqualTo("MODEL_OVERLOADED");
        assertThat(error.traceId()).isEqualTo("trace-fail-model");

        // 挂起路径保存了可诊断检查点
        assertThat(checkpointCount(result.taskId())).isGreaterThan(0);
    }

    @Test
    void tool_timeout_suspends_with_error_event_and_unknown_state_prompt() {
        TraceContext.bind("trace-fail-timeout", session.sessionId());
        // 写入工具受产品文档确认门控：先呈现并确认文档，工具才能真正执行并触发超时挂起。
        modelClient.actions(knowledgeAction("执行写入"));
        modelClient.actions(presentResponse(markdown("超时文档"), List.of(source("doc-t")), List.of()));
        doReturn(knowledgeResult("ctx", "doc-t")).when(knowledgeToolProvider).search(any());
        TaskResult started = runtime.start(start(session, "执行写入", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(started.state()).isEqualTo(TaskState.WAITING_CONFIRM);
        writeTool.slow(300L, Duration.ofMillis(50));
        modelClient.actions(tool(writeTool.name(), "value"));
        modelClient.actions(finalResponse("兜底"));

        TaskResult result = runtime.confirmDocument(
                new ConfirmDocument(started.taskId(), session.sessionId(), 1),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(result.state()).isEqualTo(TaskState.SUSPENDED);
        assertThat(result.content()).contains("完成状态未知");

        List<AgentTaskEvent> events = taskStore.events(result.taskId());
        assertThat(events).extracting(AgentTaskEvent::type).contains("ERROR");
        assertThat(events.stream().anyMatch(e -> "TOOL_CALL".equals(e.type())
                && "TOOL_TIMEOUT".equals(e.errorCode()))).isTrue();
    }

    @Test
    void wiki_failure_degrades_knowledge_search_without_crashing() {
        TraceContext.bind("trace-fail-wiki", session.sessionId());
        doThrow(new RuntimeException("wiki unavailable"))
                .when(knowledgeToolProvider).search(any());
        modelClient.actions(knowledgeAction("变量注册"));
        modelClient.actions(finalResponse("已尽力回答"));

        TaskResult result = runtime.start(start(session, "查一下", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(result.state()).isEqualTo(TaskState.COMPLETED);

        AgentTaskEvent ks = taskStore.events(result.taskId()).stream()
                .filter(e -> "KNOWLEDGE_SEARCH".equals(e.type())).findFirst().orElseThrow();
        assertThat(ks.status()).isNotEqualTo("OK");
        assertThat(ks.errorCode()).isNotNull();
    }

    @Test
    void wiki_zero_results_reports_zero_count_and_continues() {
        TraceContext.bind("trace-fail-zero", session.sessionId());
        doReturn(new KnowledgeResult(List.of(), "", false, KnowledgeResult.LOW))
                .when(knowledgeToolProvider).search(any());
        modelClient.actions(knowledgeAction("不存在主题"));
        modelClient.actions(finalResponse("未找到相关资料"));

        TaskResult result = runtime.start(start(session, "查不存在的", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(result.state()).isEqualTo(TaskState.COMPLETED);

        AgentTaskEvent ks = taskStore.events(result.taskId()).stream()
                .filter(e -> "KNOWLEDGE_SEARCH".equals(e.type())).findFirst().orElseThrow();
        assertThat(ks.status()).isEqualTo("OK");
        assertThat(ks.metadata().path("count").asInt()).isZero();
    }

    @Test
    void redis_and_milvus_unavailable_degrade_memory_but_answer_completes_without_side_effects() {
        TraceContext.bind("trace-fail-memory", session.sessionId());
        doThrow(new RuntimeException("redis down"))
                .when(shortTermTurnStore).loadTurns(anyString(), anyString());
        historicalEventStore.failSearch();

        modelClient.actions(finalResponse("在记忆降级情况下给出的回答"));
        TaskResult result = runtime.start(start(session, "你好", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(result.state()).isEqualTo(TaskState.COMPLETED);

        List<AgentTaskEvent> events = taskStore.events(result.taskId());
        assertThat(events).extracting(AgentTaskEvent::type).contains("MEMORY_LOAD", "MEMORY_DEGRADED", "COMPLETE");
        AgentTaskEvent degraded = events.stream().filter(e -> "MEMORY_DEGRADED".equals(e.type())).findFirst().orElseThrow();
        assertThat(degraded.metadata().toString()).contains("MEMORY_DEGRADED", "IllegalStateException");
        assertThat(degraded.metadata().has("SHORT_TERM")).isTrue();
        assertThat(degraded.metadata().has("HISTORICAL_EVENTS")).isTrue();

        // 降级时不执行副作用工具（模型未要求工具，且恢复能力被禁用）
        assertThat(writeTool.values).isEmpty();
    }

    @Test
    void checkpoint_unavailable_fails_task_with_error_code_and_diagnostic_event() {
        TraceContext.bind("trace-fail-checkpoint", session.sessionId());
        doThrow(new RuntimeException("checkpoint store down"))
                .when(checkpointStore).save(anyString(), anyInt(), any(TaskState.class), anyString());
        modelClient.actions(finalResponse("不会到达"));

        TaskResult result = runtime.start(start(session, "你好", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(result.state()).isEqualTo(TaskState.FAILED);
        assertThat(result.content()).contains("TASK_PERSISTENCE_FAILED");

        List<AgentTaskEvent> events = taskStore.events(result.taskId());
        assertThat(events).extracting(AgentTaskEvent::type).contains("FAIL", "ERROR");
        AgentTaskEvent fail = events.stream().filter(e -> "FAIL".equals(e.type())).findFirst().orElseThrow();
        assertThat(fail.errorCode()).isEqualTo("TASK_PERSISTENCE_FAILED");
        AgentTaskEvent error = events.stream().filter(e -> "ERROR".equals(e.type())).findFirst().orElseThrow();
        assertThat(error.errorCode()).isEqualTo("TASK_PERSISTENCE_FAILED");
        assertThat(error.traceId()).isEqualTo("trace-fail-checkpoint");
    }

    @Test
    void degraded_handoff_blocks_side_effect_recovery() {
        TraceContext.bind("trace-fail-handoff", session.sessionId());
        doThrow(new RuntimeException("handoff down"))
                .when(handoffStore).loadForPrompt(anyString(), anyString(), any());
        modelClient.actions(tool(writeTool.name(), "blocked"));
        modelClient.actions(finalResponse("工具被安全阻止"));

        TaskResult result = runtime.start(start(session, "写一下", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(result.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(writeTool.values).isEmpty();

        List<AgentTaskEvent> events = taskStore.events(result.taskId());
        assertThat(events.stream().anyMatch(e -> "TOOL_CALL".equals(e.type())
                && "BLOCKED".equals(e.status()))).isTrue();
        AgentTaskEvent blocked = events.stream()
                .filter(e -> "TOOL_CALL".equals(e.type()) && "BLOCKED".equals(e.status()))
                .findFirst().orElseThrow();
        assertThat(blocked.errorCode()).isEqualTo("SIDE_EFFECT_DEGRADED");
    }

    @Test
    void duplicate_confirm_is_idempotent_without_duplicate_side_effects() {
        TraceContext.bind("trace-fail-dup", session.sessionId());
        modelClient.actions(presentResponse(markdown("重复"), List.of(source("doc-2")), List.of()));
        modelClient.actions(tool(writeTool.name(), "v1"));
        modelClient.actions(finalResponse("done"));
        doReturn(knowledgeResult("ctx", "doc-2")).when(knowledgeToolProvider).search(any());

        TaskResult started = runtime.start(start(session, "介绍", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(started.state()).isEqualTo(TaskState.WAITING_CONFIRM);
        String taskId = started.taskId();

        TaskResult first = runtime.confirmDocument(new ConfirmDocument(taskId, session.sessionId(), 1),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(first.state()).isEqualTo(TaskState.COMPLETED);
        int toolExecutionsBefore = writeTool.values.size();
        int eventCountBefore = taskStore.events(taskId).size();

        // 对已终态任务再次确认应幂等返回，不重复执行工具、不新增事件
        TaskResult second = runtime.confirmDocument(new ConfirmDocument(taskId, session.sessionId(), 1),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(second.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(writeTool.values.size()).isEqualTo(toolExecutionsBefore);
        assertThat(taskStore.events(taskId)).hasSize(eventCountBefore);
    }

    private int checkpointCount(String taskId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM task_checkpoint WHERE task_id = ?", Integer.class, taskId);
        return count == null ? 0 : count;
    }
}
