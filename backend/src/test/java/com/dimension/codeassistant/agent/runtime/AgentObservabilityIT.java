package com.dimension.codeassistant.agent.runtime;

import static com.dimension.codeassistant.agent.runtime.AgentRuntimeHarness.ask;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.dimension.codeassistant.memory.handoff.HandoffStore;
import com.dimension.codeassistant.agent.task.AgentTaskEvent;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.knowledge.KnowledgeToolProvider;
import com.dimension.codeassistant.memory.ShortTermTurn;
import com.dimension.codeassistant.memory.ShortTermTurnStore;
import com.dimension.codeassistant.observability.TaskEventView;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.observability.TraceQueryService;
import com.dimension.codeassistant.session.MessageRepository;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionRepository;
import com.dimension.codeassistant.session.SessionService;
import com.dimension.codeassistant.taskplan.TaskState;
import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * Task 14：完整任务的事件流可观测性。断言 14 个内部任务事件的覆盖、关联字段（traceId/turnId/stepId/
 * documentVersion）正确性，以及记忆事件不携带正文/敏感载荷；并验证 TraceQueryService 增量视图不破坏默认响应。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
@Import(AgentRuntimeHarness.HarnessConfig.class)
class AgentObservabilityIT {

    private static final String USER_ID = "obs-user";
    private static final String PROJECT_ID = "obs-project";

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
    private ShortTermTurnStore shortTermTurnStore;
    @Autowired
    private ToolRegistry toolRegistry;
    @Autowired
    private TraceQueryService traceQueryService;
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

    private SessionRecord session;

    @BeforeEach
    void setUp() {
        reset(knowledgeToolProvider, handoffStore);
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
        session = sessionService.create(USER_ID, "可观测性任务");
        toolRegistry.register(ToolDefinition.of(writeTool.name(), ToolPermission.WRITE).allowFor(USER_ID));
    }

    @AfterEach
    void tearDown() {
        TraceContext.clear();
    }

    @Test
    void full_task_emits_required_event_types_in_order_with_shared_correlation_fields() {
        TraceContext.bind("trace-obs-full", session.sessionId());
        modelClient.actions(knowledgeAction("变量注册"));
        modelClient.actions(presentResponse(markdown("变量注册"), List.of(source("doc-1")), List.of("假设1")));
        modelClient.actions(tool(writeTool.name(), "first-value"));
        modelClient.actions(finalResponse("完成"));
        Mockito.doReturn(knowledgeResult("变量注册 context", "doc-1"))
                .when(knowledgeToolProvider).search(any());

        TaskResult started = runtime.start(start(session, "请介绍变量注册", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(started.state()).isEqualTo(TaskState.WAITING_CONFIRM);
        String taskId = started.taskId();

        TaskResult confirmed = runtime.confirmDocument(new ConfirmDocument(taskId, session.sessionId(), 1),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(confirmed.state()).isEqualTo(TaskState.COMPLETED);

        List<AgentTaskEvent> events = taskStore.events(taskId);
        List<String> types = events.stream().map(AgentTaskEvent::type).toList();

        assertThat(types).containsSubsequence(
                "ASK", "MEMORY_LOAD", "KNOWLEDGE_SEARCH", "MODEL_OUTPUT",
                "REQUIREMENT_ENRICHED", "DOCUMENT", "DOCUMENT_CONFIRMED",
                "MEMORY_LOAD", "TOOL_CALL", "MEMORY_LOAD", "MODEL_OUTPUT",
                "MEMORY_WRITE", "COMPLETE");

        // traceId 在整条链路（含 ToolGateway 审计事件）保持一致
        assertThat(events).allSatisfy(event -> assertThat(event.traceId()).isEqualTo("trace-obs-full"));

        // turnId：所有非空 turnId 的事件共享同一轮次标识
        List<String> turnIds = events.stream().map(AgentTaskEvent::turnId)
                .filter(Objects::nonNull).distinct().toList();
        assertThat(turnIds).hasSize(1);
        assertThat(events.stream().filter(e -> "ASK".equals(e.type()) || "COMPLETE".equals(e.type())
                || "MEMORY_LOAD".equals(e.type())).findFirst().orElseThrow().turnId()).isEqualTo(turnIds.get(0));

        // stepId 单调不下降
        List<Integer> steps = events.stream()
                .map(AgentTaskEvent::stepId)
                .map(s -> s == null ? -1 : Integer.parseInt(s.replace("step-", "")))
                .toList();
        for (int i = 1; i < steps.size(); i++) {
            assertThat(steps.get(i)).isGreaterThanOrEqualTo(steps.get(i - 1));
        }

        // documentVersion 正确
        for (AgentTaskEvent event : events) {
            if (List.of("REQUIREMENT_ENRICHED", "DOCUMENT", "DOCUMENT_CONFIRMED").contains(event.type())) {
                assertThat(event.documentVersion()).isEqualTo(1);
            }
        }
        events.stream().filter(e -> "TOOL_CALL".equals(e.type()) && e.documentVersion() != null)
                .forEach(e -> assertThat(e.documentVersion()).isEqualTo(1));

        assertThat(writeTool.values).containsExactly("first-value");
    }

    @Test
    void memory_events_carry_only_counts_truncation_and_degradation_reasons_no_bodies() {
        TraceContext.bind("trace-obs-memory", session.sessionId());
        // 预置一条含敏感正文的短期记忆，验证其不会出现在任何任务事件元数据中
        shortTermTurnStore.appendTurn(USER_ID, session.sessionId(),
                new ShortTermTurn(newId(), null, "用户说：SECRET_NO_LEAK_123 是密钥", null, Instant.now(), null, List.of()));
        // 交接不可用 → 触发 MEMORY_DEGRADED
        doThrow(new IllegalStateException("handoff store down"))
                .when(handoffStore).loadForPrompt(anyString(), anyString(), any());

        modelClient.actions(finalResponse("这是普通回答"));
        TaskResult result = runtime.start(start(session, "你好", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(result.state()).isEqualTo(TaskState.COMPLETED);

        List<AgentTaskEvent> events = taskStore.events(result.taskId());
        assertThat(events).extracting(AgentTaskEvent::type).contains("MEMORY_LOAD", "MEMORY_DEGRADED");

        AgentTaskEvent memoryLoad = events.stream().filter(e -> "MEMORY_LOAD".equals(e.type())).findFirst().orElseThrow();
        assertThat(memoryLoad.metadata().path("hitCounts").path("SHORT_TERM").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(memoryLoad.status()).isEqualTo("DEGRADED");

        AgentTaskEvent degraded = events.stream().filter(e -> "MEMORY_DEGRADED".equals(e.type())).findFirst().orElseThrow();
        assertThat(degraded.metadata().toString()).contains("IllegalStateException");

        // 全量事件序列化后不得包含敏感正文
        String serialized = events.toString();
        assertThat(serialized).doesNotContain("SECRET_NO_LEAK_123");
    }

    @Test
    void trace_query_service_exposes_task_event_view_without_changing_default_trace() {
        TraceContext.bind("trace-obs-view", session.sessionId());
        modelClient.actions(finalResponse("普通回答"));
        TaskResult result = runtime.start(start(session, "介绍一下", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(result.state()).isEqualTo(TaskState.COMPLETED);

        // 默认追踪响应契约不变（字段仍为 steps/toolCalls/totalDurationMs），不因任务事件而改变
        var defaultTrace = traceQueryService.query(session.sessionId());
        assertThat(defaultTrace.sessionId()).isEqualTo(session.sessionId());
        assertThat(defaultTrace.steps()).isNotNull();
        assertThat(defaultTrace.toolCalls()).isNotNull();

        // 增量视图按任务回放完整事件流
        TaskEventView view = traceQueryService.queryTaskEventsByTask(result.taskId());
        assertThat(view.taskId()).isEqualTo(result.taskId());
        assertThat(view.events()).extracting(AgentTaskEvent::type).contains("ASK", "MEMORY_LOAD", "COMPLETE");
        // 任务已终态，按会话查活跃任务视图为空，但按任务仍可回放
        assertThat(traceQueryService.queryTaskEvents(session.sessionId()).events()).isEmpty();
    }

    @Test
    void suspended_then_resumed_task_carries_consistent_correlation_across_turns() {
        TraceContext.bind("trace-obs-suspend", session.sessionId());
        modelClient.actions(ask("需要澄清吗？"));
        TaskResult asked = runtime.start(start(session, "帮我写代码", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(asked.state()).isEqualTo(TaskState.WAITING_CONFIRM);

        modelClient.actions(finalResponse("已澄清，回答如下"));
        TaskResult answered = runtime.answer(new AnswerQuestion(asked.taskId(), session.sessionId(), "需要"),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(answered.state()).isEqualTo(TaskState.COMPLETED);

        List<AgentTaskEvent> events = taskStore.events(asked.taskId());
        assertThat(events).extracting(AgentTaskEvent::type)
                .containsSubsequence("ASK", "CLARIFY", "RESUME", "MODEL_OUTPUT", "COMPLETE");
        assertThat(events).allSatisfy(e -> assertThat(e.traceId()).isEqualTo("trace-obs-suspend"));
    }

    private static String newId() {
        return UUID.randomUUID().toString();
    }
}
