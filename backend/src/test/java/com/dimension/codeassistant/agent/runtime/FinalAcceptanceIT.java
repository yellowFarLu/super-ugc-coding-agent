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

import com.dimension.codeassistant.agent.task.AgentTaskEvent;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.knowledge.KnowledgeToolProvider;
import com.dimension.codeassistant.memory.ShortTermTurn;
import com.dimension.codeassistant.memory.ShortTermTurnStore;
import com.dimension.codeassistant.memory.handoff.HandoffStore;
import com.dimension.codeassistant.observability.TraceContext;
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
 * Task 15：最终验收。覆盖规格 14.3 的八项服务端场景，验证统一 Runtime 单入口在多轮澄清、真实 wiki
 * 文档、文档确认门、执行中恢复、普通问答、工具执行、20 轮记忆裁剪与四类记忆读取、以及 Redis/Milvus/交接
 * 降级下的行为均符合预期。本测试不依赖任何被判定为死代码的类。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
@Import(AgentRuntimeHarness.HarnessConfig.class)
class FinalAcceptanceIT {

    private static final String USER_ID = "accept-user";
    private static final String PROJECT_ID = "accept-project";

    /** 规格 §6.1 要求的产品文档十个章节。 */
    private static final List<String> DOCUMENT_SECTIONS = List.of(
            "需求背景与目标",
            "用户原始需求与澄清结论",
            "功能范围与非目标",
            "关键代码、API、平台版本和使用约束",
            "历史背景与可复用方案",
            "交互、数据和边界条件",
            "实施步骤与影响范围",
            "验收标准",
            "wiki-Agent 来源列表",
            "未验证假设、检索失败或缺失信息");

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
    private ShortTermTurnStore shortTermTurnStore;

    private SessionRecord session;

    @BeforeEach
    void setUp() {
        reset(knowledgeToolProvider, handoffStore, shortTermTurnStore);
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
        session = sessionService.create(USER_ID, "最终验收任务");
        toolRegistry.register(ToolDefinition.of(writeTool.name(), ToolPermission.WRITE).allowFor(USER_ID));
    }

    @AfterEach
    void tearDown() {
        TraceContext.clear();
    }

    @Test
    void ambiguous_requirement_triggers_clarify_then_proceeds_after_answer() {
        TraceContext.bind("trace-accept-clarify", session.sessionId());
        modelClient.actions(ask("需要改造哪个角色面板、目标 API 版本是什么？"));
        TaskResult asked = runtime.start(start(session, "帮我改造角色面板", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(asked.state()).isEqualTo(TaskState.WAITING_CONFIRM);
        assertThat(asked.content()).contains("角色面板");

        List<AgentTaskEvent> eventsAfterAsk = taskStore.events(asked.taskId());
        assertThat(eventsAfterAsk).extracting(AgentTaskEvent::type)
                .containsSubsequence("ASK", "MODEL_OUTPUT", "CLARIFY");
        // 追问阶段不产生任何副作用
        assertThat(writeTool.values).isEmpty();

        modelClient.actions(finalResponse("已澄清：改造角色面板到 API 2.0，完成如下。"));
        TaskResult answered = runtime.answer(
                new AnswerQuestion(asked.taskId(), session.sessionId(), "改造角色面板，目标 API 2.0"),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(answered.state()).isEqualTo(TaskState.COMPLETED);

        List<AgentTaskEvent> events = taskStore.events(asked.taskId());
        assertThat(events).extracting(AgentTaskEvent::type)
                .containsSubsequence("CLARIFY", "RESUME", "MODEL_OUTPUT", "COMPLETE");
        assertThat(writeTool.values).isEmpty();
    }

    @Test
    void wiki_retrieval_produces_document_with_real_sources_code_and_background() {
        TraceContext.bind("trace-accept-doc", session.sessionId());
        modelClient.actions(knowledgeAction("变量注册"));
        modelClient.actions(presentResponse(markdown("变量注册"), List.of(source("doc-var")), List.of("变量注册是否需要版本兼容仍待确认")));
        modelClient.actions(tool(writeTool.name(), "registered"));
        modelClient.actions(finalResponse("变量注册已完成"));
        org.mockito.Mockito.doReturn(knowledgeResult("变量注册 context", "doc-var"))
                .when(knowledgeToolProvider).search(any());

        TaskResult started = runtime.start(start(session, "请介绍变量注册并完成注册", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(started.state()).isEqualTo(TaskState.WAITING_CONFIRM);

        List<AgentTaskEvent> events = taskStore.events(started.taskId());
        assertThat(events).extracting(AgentTaskEvent::type)
                .containsSubsequence("KNOWLEDGE_SEARCH", "REQUIREMENT_ENRICHED", "DOCUMENT");

        // 产品文档必须包含规格 §6.1 的十个章节，且携带真实来源
        String markdown = started.content();
        assertThat(markdown).isNotNull();
        for (String section : DOCUMENT_SECTIONS) {
            assertThat(markdown).contains(section);
        }
        AgentTaskEvent documentEvent = events.stream()
                .filter(e -> "DOCUMENT".equals(e.type())).findFirst().orElseThrow();
        assertThat(documentEvent.documentVersion()).isEqualTo(1);

        // 文档未确认前不写入
        assertThat(writeTool.values).isEmpty();

        TaskResult confirmed = runtime.confirmDocument(
                new ConfirmDocument(started.taskId(), session.sessionId(), 1),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(confirmed.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(writeTool.values).containsExactly("registered");
    }

    @Test
    void no_side_effect_before_document_confirm_then_correct_task_after() {
        TraceContext.bind("trace-accept-gate", session.sessionId());
        modelClient.actions(presentResponse(markdown("写入门控文档"), List.of(source("doc-gate")), List.of()));
        modelClient.actions(tool(writeTool.name(), "after-confirm-only"));
        modelClient.actions(finalResponse("写入完成"));

        TaskResult started = runtime.start(start(session, "请写入变量", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(started.state()).isEqualTo(TaskState.WAITING_CONFIRM);
        // 文档确认前写入工具不得执行
        assertThat(writeTool.values).isEmpty();

        TaskResult confirmed = runtime.confirmDocument(
                new ConfirmDocument(started.taskId(), session.sessionId(), 1),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(confirmed.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(writeTool.values).containsExactly("after-confirm-only");

        List<AgentTaskEvent> events = taskStore.events(started.taskId());
        assertThat(events).extracting(AgentTaskEvent::type)
                .containsSubsequence("DOCUMENT_CONFIRMED", "TOOL_CALL", "COMPLETE");
    }

    @Test
    void suspend_on_question_mid_execution_then_resume_from_same_step_without_repeating() {
        TraceContext.bind("trace-accept-resume", session.sessionId());
        modelClient.actions(presentResponse(markdown("执行中恢复"), List.of(source("doc-resume")), List.of()));
        TaskResult started = runtime.start(start(session, "执行写入任务", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(started.state()).isEqualTo(TaskState.WAITING_CONFIRM);

        // 确认后执行第一个写入，然后模型在执行中提出疑问 → 任务挂起等待回答
        modelClient.actions(tool(writeTool.name(), "step-A"));
        modelClient.actions(ask("写入目标变量名需要确认吗？"));
        TaskResult suspended = runtime.confirmDocument(
                new ConfirmDocument(started.taskId(), session.sessionId(), 1),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(suspended.state()).isEqualTo(TaskState.WAITING_CONFIRM);
        assertThat(writeTool.values).containsExactly("step-A");
        assertThat(taskStore.events(started.taskId())).extracting(AgentTaskEvent::type)
                .contains("CLARIFY");

        // 回答后从原步骤继续：已完成的 step-A 不重复，仅追加 step-B
        modelClient.actions(tool(writeTool.name(), "step-B"));
        modelClient.actions(finalResponse("执行完成"));
        TaskResult resumed = runtime.answer(
                new AnswerQuestion(started.taskId(), session.sessionId(), "目标变量名是 hp"),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(resumed.state()).isEqualTo(TaskState.COMPLETED);

        assertThat(writeTool.values).containsExactly("step-A", "step-B");
        // 已完成步骤不重复：step-A 只执行一次
        assertThat(writeTool.values).containsOnlyOnce("step-A");
        assertThat(writeTool.stepIds).doesNotHaveDuplicates();

        List<AgentTaskEvent> events = taskStore.events(started.taskId());
        assertThat(events).extracting(AgentTaskEvent::type)
                .containsSubsequence("CLARIFY", "RESUME", "TOOL_CALL", "COMPLETE");
    }

    @Test
    void plain_knowledge_question_answers_directly_without_forcing_document() {
        TraceContext.bind("trace-accept-plain", session.sessionId());
        org.mockito.Mockito.doReturn(knowledgeResult("变量是用于存储数据的命名容器", "doc-plain"))
                .when(knowledgeToolProvider).search(any());
        modelClient.actions(knowledgeAction("什么是变量"));
        modelClient.actions(finalResponse("变量是用于存储数据的命名容器。"));

        TaskResult result = runtime.start(start(session, "什么是变量", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(result.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(result.content()).contains("变量");

        List<AgentTaskEvent> events = taskStore.events(result.taskId());
        List<String> types = events.stream().map(AgentTaskEvent::type).toList();
        // 普通知识问答直接回答，不强制产品文档
        assertThat(types).doesNotContain("DOCUMENT");
        assertThat(types).doesNotContain("REQUIREMENT_ENRICHED");
        assertThat(types).contains("KNOWLEDGE_SEARCH", "COMPLETE");
        assertThat(writeTool.values).isEmpty();
    }

    @Test
    void psd_template_apply_editor_tools_execute_through_runtime() {
        TraceContext.bind("trace-accept-tools", session.sessionId());
        modelClient.actions(presentResponse(markdown("工具执行文档"), List.of(source("doc-tools")), List.of()));
        modelClient.actions(tool(writeTool.name(), "applied-via-runtime"));
        modelClient.actions(finalResponse("已通过 Runtime 执行工具"));

        TaskResult started = runtime.start(start(session, "应用 PSD 生成的 UI 代码", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(started.state()).isEqualTo(TaskState.WAITING_CONFIRM);

        TaskResult confirmed = runtime.confirmDocument(
                new ConfirmDocument(started.taskId(), session.sessionId(), 1),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(confirmed.state()).isEqualTo(TaskState.COMPLETED);

        // 工具必须经 Runtime 执行并落审计事件，不能旁路
        assertThat(writeTool.values).containsExactly("applied-via-runtime");
        AgentTaskEvent toolCall = taskStore.events(started.taskId()).stream()
                .filter(e -> "TOOL_CALL".equals(e.type())).findFirst().orElseThrow();
        assertThat(toolCall.status()).isEqualTo("OK");
        assertThat(toolCall.stepId()).startsWith("step-");
        assertThat(toolCall.documentVersion()).isEqualTo(1);
    }

    @Test
    void after_20_turns_prompt_contains_only_latest_20_and_reads_all_four_memory_types() {
        TraceContext.bind("trace-accept-memory", session.sessionId());
        // 预置 25 个完整轮次（固定两位编号，避免子串误判），存储只保留最近 20 个
        for (int index = 1; index <= 25; index++) {
            shortTermTurnStore.appendTurn(USER_ID, session.sessionId(), turn(index));
        }
        modelClient.actions(finalResponse("基于历史给出回答"));

        TaskResult result = runtime.start(start(session, "总结一下之前的讨论", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(result.state()).isEqualTo(TaskState.COMPLETED);

        assertThat(modelClient.recordedPrompts()).isNotEmpty();
        String prompt = modelClient.recordedPrompts().get(modelClient.recordedPrompts().size() - 1);
        // 最近 20 轮（turn-06..turn-25）进入 Prompt
        for (int index = 6; index <= 25; index++) {
            assertThat(prompt).contains("seed-user-%02d".formatted(index));
        }
        // 最早 5 轮（turn-01..turn-05）被裁掉，不得出现在 Prompt 中
        for (int index = 1; index <= 5; index++) {
            assertThat(prompt).doesNotContain("seed-user-%02d".formatted(index));
        }

        // 四类记忆（短期/档案/交接/历史）均被读取：hitCounts 四个键齐全
        AgentTaskEvent memoryLoad = taskStore.events(result.taskId()).stream()
                .filter(e -> "MEMORY_LOAD".equals(e.type())).findFirst().orElseThrow();
        var hitCounts = memoryLoad.metadata().path("hitCounts");
        assertThat(hitCounts.has("SHORT_TERM")).isTrue();
        assertThat(hitCounts.has("USER_PROFILE")).isTrue();
        assertThat(hitCounts.has("HANDOFF")).isTrue();
        assertThat(hitCounts.has("HISTORICAL_EVENTS")).isTrue();
        assertThat(hitCounts.path("SHORT_TERM").asInt()).isEqualTo(20);
    }

    @Test
    void redis_or_milvus_degradation_does_not_block_qa_and_memory_cannot_bypass_gates() {
        TraceContext.bind("trace-accept-degrade", session.sessionId());

        // Part A：Redis + Milvus 降级不阻断普通问答
        doThrow(new RuntimeException("redis down"))
                .when(shortTermTurnStore).loadTurns(anyString(), anyString());
        historicalEventStore.failSearch();
        modelClient.actions(finalResponse("降级情况下仍给出回答"));
        TaskResult degraded = runtime.start(start(session, "你好", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(degraded.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(writeTool.values).isEmpty();
        assertThat(taskStore.events(degraded.taskId())).extracting(AgentTaskEvent::type)
                .contains("MEMORY_DEGRADED", "COMPLETE");

        // Part B：交接状态不可用时，副作用工具被门控拦截（记忆不能绕过文档/权限门）
        reset(shortTermTurnStore, handoffStore);
        historicalEventStore.reset();
        SessionRecord sessionB = sessionService.create(USER_ID, "降级门控任务");
        toolRegistry.register(ToolDefinition.of(writeTool.name(), ToolPermission.WRITE).allowFor(USER_ID));
        doThrow(new RuntimeException("handoff down"))
                .when(handoffStore).loadForPrompt(anyString(), anyString(), any());
        modelClient.actions(tool(writeTool.name(), "must-be-blocked"));
        modelClient.actions(finalResponse("工具被安全阻止"));
        TaskResult gated = runtime.start(start(sessionB, "写一下代码", PROJECT_ID),
                new AgentRuntimeHarness.RecordingSink());
        assertThat(gated.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(writeTool.values).isEmpty();

        AgentTaskEvent blocked = taskStore.events(gated.taskId()).stream()
                .filter(e -> "TOOL_CALL".equals(e.type()) && "BLOCKED".equals(e.status()))
                .findFirst().orElseThrow();
        assertThat(blocked.errorCode()).isEqualTo(UnifiedAgentRuntime.SIDE_EFFECT_DEGRADED);
    }

    private static ShortTermTurn turn(int index) {
        String id = "turn-%02d".formatted(index);
        return new ShortTermTurn(id, "task-" + index,
                "seed-user-%02d".formatted(index), "seed-assistant-%02d".formatted(index),
                Instant.now().plusSeconds(index), null, List.of());
    }
}
