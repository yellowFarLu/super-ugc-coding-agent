package com.dimension.codeassistant.agent.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import com.dimension.codeassistant.agent.model.AgentAction;
import com.dimension.codeassistant.agent.model.AgentActionParser;
import com.dimension.codeassistant.agent.model.AgentModelRequest;
import com.dimension.codeassistant.agent.model.AgentModelResponse;
import com.dimension.codeassistant.agent.task.AgentTask;
import com.dimension.codeassistant.agent.task.AgentTaskEvent;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.agent.task.WaitReason;
import com.dimension.codeassistant.agent.tool.AgentTool;
import com.dimension.codeassistant.agent.tool.ToolCommand;
import com.dimension.codeassistant.agent.tool.ToolExecutionContext;
import com.dimension.codeassistant.agent.tool.ToolResult;
import com.dimension.codeassistant.knowledge.KnowledgeResult;
import com.dimension.codeassistant.knowledge.KnowledgeSource;
import com.dimension.codeassistant.knowledge.KnowledgeToolProvider;
import com.dimension.codeassistant.memory.MemoryExtractionJobRepository;
import com.dimension.codeassistant.memory.ShortTermTurn;
import com.dimension.codeassistant.memory.ShortTermTurnStore;
import com.dimension.codeassistant.memory.handoff.HandoffStore;
import com.dimension.codeassistant.memory.history.HistoricalEvent;
import com.dimension.codeassistant.memory.history.HistoricalEventQuery;
import com.dimension.codeassistant.memory.history.HistoricalEventStore;
import com.dimension.codeassistant.orchestration.ModelClient;
import com.dimension.codeassistant.orchestration.ModelUnavailableException;
import com.dimension.codeassistant.scope.ScopeGuard;
import com.dimension.codeassistant.session.MessageRepository;
import com.dimension.codeassistant.session.SessionMessage;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionRepository;
import com.dimension.codeassistant.session.SessionService;
import com.dimension.codeassistant.taskplan.CheckpointStore;
import com.dimension.codeassistant.taskplan.TaskCheckpoint;
import com.dimension.codeassistant.taskplan.TaskState;
import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class UnifiedAgentRuntimeTest {

    private static final String USER_ID = "runtime-test-user";

    @Autowired
    private UnifiedAgentRuntime runtime;

    @Autowired
    private SessionService sessionService;

    @Autowired
    private SessionRepository sessionRepository;

    @MockitoSpyBean
    private MessageRepository messageRepository;

    @MockitoSpyBean
    private AgentTaskStore taskStore;

    private boolean seedConfirmedDocument;

    @Autowired
    private ShortTermTurnStore turnStore;

    @Autowired
    private MemoryExtractionJobRepository memoryJobRepository;

    @Autowired
    private ToolRegistry toolRegistry;

    @Autowired
    private RecordingWriteTool writeTool;

    @Autowired
    private ScriptedModelClient modelClient;

    @Autowired
    private InMemoryHistoricalEventStore historicalEventStore;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    private HandoffStore handoffStore;

    @MockitoSpyBean
    private KnowledgeToolProvider knowledgeToolProvider;

    @MockitoSpyBean
    private CheckpointStore checkpointStore;

    @BeforeEach
    void reset() {
        for (String table : List.of("historical_event_job", "memory_extraction_job",
                "agent_write_step", "agent_handoff_node", "agent_handoff_data_ref", "agent_handoff_abandoned_path",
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
        writeTool.reset();
        historicalEventStore.reset();
        toolRegistry.register(ToolDefinition.of(writeTool.name(), ToolPermission.WRITE).allowFor(USER_ID));
        seedConfirmedDocument = true;
        doAnswer(invocation -> {
            AgentTask created = (AgentTask) invocation.callRealMethod();
            if (!seedConfirmedDocument) {
                return created;
            }
            jdbcTemplate.update("""
                    INSERT INTO agent_task_document
                        (task_id, document_version, markdown, sources_json, assumptions_json,
                         content_hash, confirmed_by, confirmed_at)
                    VALUES (?, 1, ?, '[]', '[]', 'seed-hash', ?, CURRENT_TIMESTAMP(6))
                    """, created.taskId(), "# 已确认文档", created.userId());
            jdbcTemplate.update("UPDATE agent_task SET current_document_version = 1 WHERE task_id = ?",
                    created.taskId());
            return new AgentTask(created.taskId(), created.sessionId(), created.userId(), created.source(),
                    created.state(), created.waitReason(), created.currentStep(), 1, created.active(),
                    created.createdAt(), created.updatedAt(), created.completedAt());
        }).when(taskStore).create(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void short_confirmation_carries_previous_assistant_options_into_current_input() {
        List<ShortTermTurn> turns = List.of(new ShortTermTurn("turn-1", "task-1", "请实现背包排序",
                "需要我帮你：1. 生成 UI 绑定；2. 输出 JSON Schema？", Instant.now(), null, List.of()));

        String input = UnifiedAgentRuntime.continuationInput("需要", turns);

        assertThat(input).contains("【上一轮助手消息】");
        assertThat(input).contains("生成 UI 绑定");
        assertThat(input).contains("【用户确认】需要");
        assertThat(input).contains("不要重新询问需求");
    }

    @Test
    void normal_message_is_not_treated_as_continuation() {
        List<ShortTermTurn> turns = List.of(new ShortTermTurn("turn-1", "task-1", "旧需求",
                "需要我帮你：1. 生成 UI 绑定？", Instant.now(), null, List.of()));

        assertThat(UnifiedAgentRuntime.continuationInput("新增背包排序", turns)).isEqualTo("新增背包排序");
        assertThat(UnifiedAgentRuntime.continuationInput("需要", List.of())).isEqualTo("需要");
    }

    @Test
    void multiple_questions_keep_one_task_and_merge_original_requirement_and_answers() {
        SessionRecord session = sessionService.create(USER_ID, "多轮澄清");
        modelClient.actions(ask("目标平台版本是什么？"));
        modelClient.actions(ask("需要修改哪个现有面板？"));
        modelClient.actions(finalResponse("已完成```lua\nprint('ok')\n```"));
        RecordingSink firstSink = new RecordingSink(false);

        TaskResult first = runtime.start(command(session, "请完成 Lua 任务：优化面板"), firstSink);

        assertThat(first.state()).isEqualTo(TaskState.WAITING_CONFIRM);
        assertThat(first.waitReason()).isEqualTo(WaitReason.QUESTION);
        assertThat(first.clarify().questions()).containsExactly("目标平台版本是什么？");
        assertThat(firstSink.names()).doesNotContain("delta");
        assertThat(turnStore.loadTurns(USER_ID, session.sessionId()))
                .extracting(ShortTermTurn::userContent, ShortTermTurn::assistantContent)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(
                        "请完成 Lua 任务：优化面板", "目标平台版本是什么？"));

        TaskResult second = runtime.answer(new AnswerQuestion(first.taskId(), session.sessionId(), "2.0"),
                new RecordingSink(false));
        assertThat(second.taskId()).isEqualTo(first.taskId());
        assertThat(second.state()).isEqualTo(TaskState.WAITING_CONFIRM);
        assertThat(second.waitReason()).isEqualTo(WaitReason.QUESTION);

        TaskResult completed = runtime.answer(new AnswerQuestion(first.taskId(), session.sessionId(), "背包面板"),
                new RecordingSink(false));

        assertThat(completed.taskId()).isEqualTo(first.taskId());
        assertThat(completed.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(completed.codeBlocks()).containsExactly("print('ok')\n");
        assertThat(modelClient.prompts.get(2))
                .contains("请完成 Lua 任务：优化面板", "目标平台版本是什么？", "2.0", "需要修改哪个现有面板？", "背包面板");
        assertThat(messageRepository.listBySession(session.sessionId()))
                .extracting(message -> message.role() + ":" + message.content())
                .containsExactly(
                        "USER:请完成 Lua 任务：优化面板",
                        "ASSISTANT:目标平台版本是什么？",
                        "USER:2.0",
                        "ASSISTANT:需要修改哪个现有面板？",
                        "USER:背包面板",
                        "ASSISTANT:已完成```lua\nprint('ok')\n```");
        assertThat(turnStore.loadTurns(USER_ID, session.sessionId())).hasSize(3);
        assertThat(taskStore.events(first.taskId())).extracting(AgentTaskEvent::type)
                .contains("CLARIFY", "RESUME", "COMPLETE");
        AgentTask persisted = taskStore.getOwned(first.taskId(), session.sessionId());
        assertThat(persisted.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(memoryJobCount(session.sessionId())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM historical_event_job WHERE task_id = ?", Integer.class, first.taskId()))
                .isEqualTo(1);
    }

    @Test
    void consecutive_knowledge_results_return_to_the_next_prompt_without_document_wait() {
        SessionRecord session = sessionService.create(USER_ID, "知识反馈");
        doReturn(knowledge("first-result", "doc-1"), knowledge("second-result", "doc-2"))
                .when(knowledgeToolProvider).search(any());
        modelClient.actions(knowledge("变量注册"));
        modelClient.actions(knowledge("事件绑定"));
        modelClient.actions(finalResponse("知识回答"));

        TaskResult result = runtime.start(command(session, "请完成 Lua 知识查询"), new RecordingSink(false));

        assertThat(result.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(result.waitReason()).isNull();
        assertThat(modelClient.prompts.get(1)).contains("first-result").doesNotContain("second-result");
        assertThat(modelClient.prompts.get(2)).contains("first-result", "second-result");
        assertThat(messageRepository.listBySession(session.sessionId()))
                .extracting(SessionMessage::content)
                .containsExactly("请完成 Lua 知识查询", "知识回答");
        assertThat(taskStore.getOwned(result.taskId(), session.sessionId()).waitReason()).isNull();
    }

    @Test
    void tool_checkpoint_resumes_after_question_without_repeating_completed_steps() {
        SessionRecord session = sessionService.create(USER_ID, "工具追问");
        modelClient.actions(new AgentModelResponse(List.of(
                tool("recording_write", "first").actions().get(0), ask("第二步参数是什么？").actions().get(0)), null));
        modelClient.actions(new AgentModelResponse(List.of(
                tool("recording_write", "second").actions().get(0),
                finalResponse("两步均完成").actions().get(0)), null));

        TaskResult waiting = runtime.start(command(session, "请完成 Lua 两步任务"), new RecordingSink(false));
        TaskResult completed = runtime.answer(new AnswerQuestion(waiting.taskId(), session.sessionId(), "使用 second"),
                new RecordingSink(false));

        assertThat(completed.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(writeTool.values).containsExactly("first", "second");
        assertThat(writeTool.stepIds).doesNotHaveDuplicates();
        List<TaskCheckpoint> checkpoints = jdbcTemplate.query(
                "SELECT task_id, step_index, state, payload_json, updated_at FROM task_checkpoint WHERE task_id = ? ORDER BY step_index",
                (rs, rowNum) -> new TaskCheckpoint(rs.getString("task_id"), rs.getInt("step_index"),
                        TaskState.valueOf(rs.getString("state")), rs.getString("payload_json"),
                        rs.getTimestamp("updated_at").toInstant()), waiting.taskId());
        assertThat(checkpoints).extracting(TaskCheckpoint::stepIndex).doesNotHaveDuplicates();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT checkpoint_step FROM agent_handoff WHERE task_id = ?", Integer.class, waiting.taskId()))
                .isEqualTo(completed.taskView().task().currentStep());
    }

    @Test
    void invalid_model_output_is_corrected_at_most_twice_then_suspended() {
        SessionRecord session = sessionService.create(USER_ID, "非法输出");
        modelClient.failures(invalidProtocol(), invalidProtocol(), invalidProtocol());

        TaskResult result = runtime.start(command(session, "请完成 Lua 任务"), new RecordingSink(false));

        assertThat(result.state()).isEqualTo(TaskState.SUSPENDED);
        assertThat(modelClient.prompts).hasSize(3);
        assertThat(taskStore.getOwned(result.taskId(), session.sessionId()).state()).isEqualTo(TaskState.SUSPENDED);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT state FROM task_checkpoint WHERE task_id = ? ORDER BY step_index DESC LIMIT 1",
                String.class, result.taskId())).isEqualTo("SUSPENDED");
    }

    @Test
    void thirteenth_model_round_is_not_called_and_task_is_suspended() {
        SessionRecord session = sessionService.create(USER_ID, "轮次上限");
        for (int index = 0; index < 12; index++) {
            modelClient.actions(tool("recording_write", "step-" + index));
        }

        TaskResult result = runtime.start(command(session, "请完成 Lua 长任务"), new RecordingSink(false));

        assertThat(result.state()).isEqualTo(TaskState.SUSPENDED);
        assertThat(modelClient.prompts).hasSize(12);
        assertThat(writeTool.values).hasSize(12);
        assertThat(result.content()).contains("12");
    }

    @Test
    void cancelled_task_cannot_resume() {
        SessionRecord session = sessionService.create(USER_ID, "取消任务");
        modelClient.actions(ask("还需要继续吗？"));
        TaskResult waiting = runtime.start(command(session, "请完成 Lua 任务"), new RecordingSink(false));

        AgentTask cancelled = runtime.cancel(new CancelTask(waiting.taskId(), session.sessionId()));

        assertThat(cancelled.state()).isEqualTo(TaskState.CANCELLED);
        assertThatThrownBy(() -> runtime.resume(new ResumeTask(waiting.taskId(), session.sessionId()),
                new RecordingSink(false))).hasRootCauseInstanceOf(IllegalStateException.class);
        assertThat(taskStore.getOwned(waiting.taskId(), session.sessionId()).state())
                .isEqualTo(TaskState.CANCELLED);
    }

    @Test
    void disconnect_suspends_without_short_term_turn_and_resume_saves_only_complete_response() {
        SessionRecord session = sessionService.create(USER_ID, "断连恢复");
        String fullResponse = "完整回答：" + "可恢复内容".repeat(20);
        modelClient.actions(finalResponse(fullResponse));
        RecordingSink disconnected = new RecordingSink(true);

        TaskResult suspended = runtime.start(command(session, "请完成 Lua 断连任务"), disconnected);

        assertThat(suspended.state()).isEqualTo(TaskState.SUSPENDED);
        assertThat(disconnected.deltaText()).hasSizeLessThan(fullResponse.length()).isNotEmpty();
        assertThat(messageRepository.listBySession(session.sessionId()))
                .extracting(SessionMessage::role, SessionMessage::content)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("USER", "请完成 Lua 断连任务"));
        assertThat(turnStore.loadTurns(USER_ID, session.sessionId())).isEmpty();
        assertThat(memoryJobCount(session.sessionId())).isZero();

        modelClient.actions(finalResponse(fullResponse));
        TaskResult resumed = runtime.resume(new ResumeTask(suspended.taskId(), session.sessionId()),
                new RecordingSink(false));

        assertThat(resumed.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(messageRepository.listBySession(session.sessionId()))
                .extracting(SessionMessage::role, SessionMessage::content)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("USER", "请完成 Lua 断连任务"),
                        org.assertj.core.groups.Tuple.tuple("ASSISTANT", fullResponse));
        assertThat(turnStore.loadTurns(USER_ID, session.sessionId()))
                .singleElement().satisfies(turn -> {
                    assertThat(turn.userContent()).isEqualTo("请完成 Lua 断连任务");
                    assertThat(turn.assistantContent()).isEqualTo(fullResponse);
                });
        assertThat(memoryJobCount(session.sessionId())).isEqualTo(1);
    }

    @Test
    void resume_executes_remaining_checkpointed_action_without_replaying_completed_tool() {
        SessionRecord session = sessionService.create(USER_ID, "剩余动作恢复");
        String fullResponse = "恢复后的完整回答" + "y".repeat(80);
        modelClient.actions(new AgentModelResponse(List.of(
                tool("recording_write", "completed-before-disconnect").actions().get(0),
                finalResponse(fullResponse).actions().get(0)), null));

        TaskResult suspended = runtime.start(command(session, "请完成 Lua 动作恢复任务"), new RecordingSink(true));
        int promptsBeforeResume = modelClient.prompts.size();
        TaskResult resumed = runtime.resume(new ResumeTask(suspended.taskId(), session.sessionId()),
                new RecordingSink(false));

        assertThat(resumed.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(resumed.content()).isEqualTo(fullResponse);
        assertThat(writeTool.values).containsExactly("completed-before-disconnect");
        assertThat(modelClient.prompts).hasSize(promptsBeforeResume);
    }

    @Test
    void degraded_handoff_allows_new_final_answer_but_blocks_side_effects() {
        SessionRecord session = sessionService.create(USER_ID, "降级新问答");
        doThrow(new IllegalStateException("handoff read unavailable"))
                .when(handoffStore).loadForPrompt(anyString(), anyString(), any());
        modelClient.actions(tool("recording_write", "must-not-run"));
        modelClient.actions(finalResponse("普通回答仍可完成"));

        TaskResult result = runtime.start(command(session, "请完成 Lua 降级任务"), new RecordingSink(false));

        assertThat(result.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(writeTool.values).isEmpty();
        assertThat(modelClient.prompts.get(1)).contains("SIDE_EFFECT_DEGRADED");
    }

    @Test
    void degraded_handoff_rejects_resume_before_model_or_side_effects() {
        SessionRecord session = sessionService.create(USER_ID, "降级恢复");
        modelClient.actions(finalResponse("断连前的完整回答" + "x".repeat(80)));
        TaskResult suspended = runtime.start(command(session, "请完成 Lua 恢复任务"), new RecordingSink(true));
        modelClient.actions(tool("recording_write", "must-not-run"));
        int promptsBefore = modelClient.prompts.size();
        doThrow(new IllegalStateException("handoff read unavailable"))
                .when(handoffStore).loadForPrompt(anyString(), anyString(), any());

        assertThatThrownBy(() -> runtime.resume(new ResumeTask(suspended.taskId(), session.sessionId()),
                new RecordingSink(false))).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("恢复");

        assertThat(modelClient.prompts).hasSize(promptsBefore);
        assertThat(writeTool.values).isEmpty();
        assertThat(taskStore.getOwned(suspended.taskId(), session.sessionId()).state())
                .isEqualTo(TaskState.SUSPENDED);
    }

    @Test
    void out_of_scope_refusal_completes_without_agent_model_call() {
        SessionRecord session = sessionService.create(USER_ID, "范围守卫");

        TaskResult result = runtime.start(command(session, "今天天气怎么样"), new RecordingSink(false));

        assertThat(result.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(result.content()).isEqualTo(ScopeGuard.REFUSAL);
        assertThat(modelClient.prompts).isEmpty();
        assertThat(messageRepository.listBySession(session.sessionId()))
                .extracting(SessionMessage::role, SessionMessage::content)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("USER", "今天天气怎么样"),
                        org.assertj.core.groups.Tuple.tuple("ASSISTANT", ScopeGuard.REFUSAL));
    }

    @Test
    void checkpoint_is_visible_to_other_transactions_while_final_response_is_in_flight() throws Exception {
        SessionRecord session = sessionService.create(USER_ID, "事务可见性");
        modelClient.actions(new AgentModelResponse(List.of(
                tool("recording_write", "committed-before-final").actions().get(0),
                finalResponse("完整回答" + "x".repeat(80)).actions().get(0)), null));
        CountDownLatch deltaEntered = new CountDownLatch(1);
        CountDownLatch releaseDelta = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<TaskResult> execution = executor.submit(() -> runtime.start(command(session, "请完成 Lua 事务任务"),
                new RecordingSink(false, deltaEntered, releaseDelta)));

        try {
            assertThat(deltaEntered.await(5, TimeUnit.SECONDS)).isTrue();
            Integer committedCheckpoints = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM task_checkpoint c
                    JOIN agent_task t ON t.task_id = c.task_id
                    WHERE t.session_id = ?
                    """, Integer.class, session.sessionId());
            assertThat(committedCheckpoints).isGreaterThanOrEqualTo(2);
        } finally {
            releaseDelta.countDown();
            execution.get(5, TimeUnit.SECONDS);
            executor.shutdownNow();
        }
        assertThat(execution.get(5, TimeUnit.SECONDS).state()).isEqualTo(TaskState.COMPLETED);
    }

    @Test
    void concurrent_resume_has_one_database_claimant_and_does_not_wait_for_running_loop() throws Exception {
        SessionRecord session = sessionService.create(USER_ID, "并发恢复");
        modelClient.failures(new ModelUnavailableException("TEST_UNAVAILABLE"));
        TaskResult suspended = runtime.start(command(session, "请完成 Lua 并发恢复任务"), new RecordingSink(false));
        modelClient.actions(new AgentModelResponse(List.of(
                tool("recording_write", "only-once").actions().get(0),
                finalResponse("仅执行一次").actions().get(0)), null));
        CountDownLatch modelEntered = new CountDownLatch(1);
        CountDownLatch releaseModel = new CountDownLatch(1);
        modelClient.blockNextAction(modelEntered, releaseModel);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        Future<TaskResult> first = executor.submit(() -> runtime.resume(
                new ResumeTask(suspended.taskId(), session.sessionId()), new RecordingSink(false)));

        try {
            assertThat(modelEntered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<TaskResult> second = executor.submit(() -> runtime.resume(
                    new ResumeTask(suspended.taskId(), session.sessionId()), new RecordingSink(false)));
            assertThatThrownBy(() -> second.get(1, TimeUnit.SECONDS))
                    .hasRootCauseInstanceOf(IllegalStateException.class);
        } finally {
            releaseModel.countDown();
            first.get(5, TimeUnit.SECONDS);
            executor.shutdownNow();
        }
        assertThat(first.get(5, TimeUnit.SECONDS).state()).isEqualTo(TaskState.COMPLETED);
        assertThat(writeTool.values).containsExactly("only-once");
        assertThat(modelClient.prompts).hasSize(2);
    }

    @Test
    void resume_is_rejected_immediately_while_running_lease_is_active() throws Exception {
        SessionRecord session = sessionService.create(USER_ID, "活跃租约拒绝恢复");
        modelClient.actions(finalResponse("仍由原执行者完成"));
        CountDownLatch modelEntered = new CountDownLatch(1);
        CountDownLatch releaseModel = new CountDownLatch(1);
        modelClient.blockNextAction(modelEntered, releaseModel);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        RecordingSink sink = new RecordingSink(false);
        Future<TaskResult> execution = executor.submit(() -> runtime.start(
                command(session, "请完成 Lua 活跃租约任务"), sink));

        try {
            assertThat(modelEntered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> runtime.resume(new ResumeTask(sink.taskId(), session.sessionId()),
                    new RecordingSink(false))).hasRootCauseInstanceOf(IllegalStateException.class);
            assertThat(modelClient.prompts).hasSize(1);
        } finally {
            releaseModel.countDown();
            execution.get(5, TimeUnit.SECONDS);
            executor.shutdownNow();
        }
        assertThat(execution.get(5, TimeUnit.SECONDS).state()).isEqualTo(TaskState.COMPLETED);
        assertThat(modelClient.prompts).hasSize(1);
    }

    @Test
    void cancel_returns_while_model_is_in_flight_and_prevents_pending_write() throws Exception {
        SessionRecord session = sessionService.create(USER_ID, "运行中取消");
        modelClient.actions(new AgentModelResponse(List.of(
                tool("recording_write", "must-not-run").actions().get(0),
                finalResponse("不应完成").actions().get(0)), null));
        CountDownLatch modelEntered = new CountDownLatch(1);
        CountDownLatch releaseModel = new CountDownLatch(1);
        modelClient.blockNextAction(modelEntered, releaseModel);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        RecordingSink sink = new RecordingSink(false);
        Future<TaskResult> execution = executor.submit(() -> runtime.start(
                command(session, "请完成 Lua 可取消任务"), sink));

        try {
            assertThat(modelEntered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<AgentTask> cancellation = executor.submit(() -> runtime.cancel(
                    new CancelTask(sink.taskId(), session.sessionId())));
            AgentTask cancelled = cancellation.get(1, TimeUnit.SECONDS);
            assertThat(cancelled.state()).isEqualTo(TaskState.CANCELLED);
        } finally {
            releaseModel.countDown();
            execution.get(5, TimeUnit.SECONDS);
            executor.shutdownNow();
        }
        assertThat(execution.get(5, TimeUnit.SECONDS).state()).isEqualTo(TaskState.CANCELLED);
        assertThat(writeTool.values).isEmpty();
    }

    @Test
    void ask_user_discards_precomputed_write_and_final_and_requires_new_model_decision() {
        SessionRecord session = sessionService.create(USER_ID, "澄清后重判");
        modelClient.actions(new AgentModelResponse(List.of(
                ask("是否执行后续写入？").actions().get(0),
                tool("recording_write", "stale-write").actions().get(0),
                finalResponse("过期的预生成回答").actions().get(0)), null));
        modelClient.actions(finalResponse("已根据回答放弃后续动作"));
        TaskResult waiting = runtime.start(command(session, "请完成 Lua 任务"), new RecordingSink(false));

        TaskResult completed = runtime.answer(new AnswerQuestion(waiting.taskId(), session.sessionId(),
                "不要执行写入，继续 Lua 回答"), new RecordingSink(false));

        assertThat(completed.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(completed.content()).isEqualTo("已根据回答放弃后续动作");
        assertThat(writeTool.values).isEmpty();
        assertThat(modelClient.prompts).hasSize(2);
        assertThat(modelClient.prompts.get(1))
                .contains("请完成 Lua 任务", "是否执行后续写入？", "不要执行写入，继续 Lua 回答");
    }

    @Test
    void checkpoint_write_failure_fails_task_without_final() {
        SessionRecord session = sessionService.create(USER_ID, "检查点写失败");
        doThrow(new IllegalStateException("checkpoint write unavailable"))
                .when(checkpointStore).save(anyString(), anyInt(), any(TaskState.class), anyString());
        modelClient.actions(tool("recording_write", "must-not-run"));

        TaskResult result = runtime.start(command(session, "请完成 Lua 写失败任务"), new RecordingSink(false));

        assertThat(result.state()).isEqualTo(TaskState.FAILED);
        assertThat(writeTool.values).isEmpty();
        assertThat(modelClient.prompts).isEmpty();
        assertThat(turnStore.loadTurns(USER_ID, session.sessionId())).isEmpty();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM memory_extraction_job WHERE session_id = ?",
                Integer.class, session.sessionId())).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM historical_event_job WHERE task_id = ?",
                Integer.class, result.taskId())).isZero();
        assertThat(messageRepository.listBySession(session.sessionId()))
                .extracting(SessionMessage::role, SessionMessage::content)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("USER", "请完成 Lua 写失败任务"));

        int promptsBeforeResume = modelClient.prompts.size();
        assertThatThrownBy(() -> runtime.resume(new ResumeTask(result.taskId(), session.sessionId()),
                new RecordingSink(false))).hasRootCauseInstanceOf(IllegalStateException.class);
        assertThat(modelClient.prompts).hasSize(promptsBeforeResume);
    }

    @Test
    void handoff_write_failure_fails_task_without_final() {
        SessionRecord session = sessionService.create(USER_ID, "交接写失败");
        doThrow(new IllegalStateException("handoff write unavailable"))
                .when(handoffStore).synchronize(any());
        modelClient.actions(finalResponse("无交接的普通回答"));

        TaskResult result = runtime.start(command(session, "请完成 Lua 交接写失败任务"), new RecordingSink(false));

        assertThat(result.state()).isEqualTo(TaskState.FAILED);
        assertThat(modelClient.prompts).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM agent_handoff WHERE task_id = ?",
                Integer.class, result.taskId())).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM task_checkpoint WHERE task_id = ?",
                Integer.class, result.taskId())).isZero();
        assertThat(turnStore.loadTurns(USER_ID, session.sessionId())).isEmpty();
        assertThat(messageRepository.listBySession(session.sessionId()))
                .extracting(SessionMessage::content).doesNotContain("无交接的普通回答");
    }

    @Test
    void checkpoint_write_failure_fails_before_disconnect_and_is_not_resumable() {
        SessionRecord session = sessionService.create(USER_ID, "写失败不可恢复");
        doThrow(new IllegalStateException("checkpoint write unavailable"))
                .when(checkpointStore).save(anyString(), anyInt(), any(TaskState.class), anyString());
        modelClient.actions(finalResponse("不能半截保存" + "x".repeat(80)));

        TaskResult failed = runtime.start(command(session, "请完成 Lua 写失败断连任务"), new RecordingSink(true));

        assertThat(failed.state()).isEqualTo(TaskState.FAILED);
        int promptsBeforeResume = modelClient.prompts.size();
        assertThatThrownBy(() -> runtime.resume(new ResumeTask(failed.taskId(), session.sessionId()),
                new RecordingSink(false))).hasRootCauseInstanceOf(IllegalStateException.class);
        assertThat(modelClient.prompts).hasSize(promptsBeforeResume);
        assertThat(turnStore.loadTurns(USER_ID, session.sessionId())).isEmpty();
        assertThat(messageRepository.listBySession(session.sessionId()))
                .extracting(SessionMessage::role, SessionMessage::content)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("USER", "请完成 Lua 写失败断连任务"));
    }

    @Test
    void checkpoint_write_failure_after_write_stops_before_final() {
        SessionRecord session = sessionService.create(USER_ID, "工具后写失败");
        AtomicInteger saves = new AtomicInteger();
        doAnswer(invocation -> {
            if (saves.incrementAndGet() >= 3) {
                throw new IllegalStateException("checkpoint write unavailable after tool");
            }
            return invocation.callRealMethod();
        }).when(checkpointStore).save(anyString(), anyInt(), any(TaskState.class), anyString());
        modelClient.actions(new AgentModelResponse(List.of(
                tool("recording_write", "executed-once").actions().get(0),
                finalResponse("写失败后不应保存").actions().get(0)), null));

        TaskResult result = runtime.start(command(session, "请完成 Lua 工具后写失败任务"), new RecordingSink(false));

        assertThat(result.state()).isEqualTo(TaskState.FAILED);
        assertThat(writeTool.values).containsExactly("executed-once");
        assertThat(turnStore.loadTurns(USER_ID, session.sessionId())).isEmpty();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM memory_extraction_job WHERE session_id = ?",
                Integer.class, session.sessionId())).isZero();
        assertThat(messageRepository.listBySession(session.sessionId()))
                .extracting(SessionMessage::content).doesNotContain("写失败后不应保存");
    }

    @Test
    void out_of_scope_clarification_answer_completes_with_refusal_without_running_pending_actions() {
        SessionRecord session = sessionService.create(USER_ID, "回答范围守卫");
        modelClient.actions(new AgentModelResponse(List.of(
                ask("接下来要做什么？").actions().get(0),
                tool("recording_write", "must-not-run").actions().get(0)), null));
        TaskResult waiting = runtime.start(command(session, "请完成 Lua 任务"), new RecordingSink(false));

        TaskResult refused = runtime.answer(new AnswerQuestion(waiting.taskId(), session.sessionId(),
                "今天天气怎么样"), new RecordingSink(false));

        assertThat(refused.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(refused.content()).isEqualTo(ScopeGuard.REFUSAL);
        assertThat(modelClient.prompts).hasSize(1);
        assertThat(writeTool.values).isEmpty();
        assertThat(messageRepository.listBySession(session.sessionId()))
                .extracting(SessionMessage::role, SessionMessage::content)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("USER", "请完成 Lua 任务"),
                        org.assertj.core.groups.Tuple.tuple("ASSISTANT", "接下来要做什么？"),
                        org.assertj.core.groups.Tuple.tuple("USER", "今天天气怎么样"),
                        org.assertj.core.groups.Tuple.tuple("ASSISTANT", ScopeGuard.REFUSAL));
    }

    @Test
    void cancel_after_write_claim_preserves_unknown_step_without_final_side_effects() throws Exception {
        SessionRecord session = sessionService.create(USER_ID, "写入认领后取消");
        modelClient.actions(new AgentModelResponse(List.of(
                tool("recording_write", "claimed-before-cancel").actions().get(0),
                finalResponse("取消后不应保存").actions().get(0)), null));
        CountDownLatch writeEntered = new CountDownLatch(1);
        CountDownLatch releaseWrite = new CountDownLatch(1);
        writeTool.blockNextExecution(writeEntered, releaseWrite);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        RecordingSink sink = new RecordingSink(false);
        Future<TaskResult> execution = executor.submit(() -> runtime.start(
                command(session, "请完成 Lua 写认领取消任务"), sink));

        try {
            assertThat(writeEntered.await(5, TimeUnit.SECONDS)).isTrue();
            AgentTask cancelled = runtime.cancel(new CancelTask(sink.taskId(), session.sessionId()));
            assertThat(cancelled.state()).isEqualTo(TaskState.CANCELLED);
        } finally {
            releaseWrite.countDown();
            try {
                execution.get(5, TimeUnit.SECONDS);
            } catch (ExecutionException ignored) {
                // A fenced writer may terminate with an execution conflict.
            }
            executor.shutdownNow();
        }
        assertThat(writeTool.values).containsExactly("claimed-before-cancel");
        assertThat(taskStore.getOwned(sink.taskId(), session.sessionId()).state()).isEqualTo(TaskState.CANCELLED);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM agent_write_step
                WHERE task_id = ? AND step_index = 1 AND state = 'STARTED'
                """, Integer.class, sink.taskId())).isEqualTo(1);
        assertThat(turnStore.loadTurns(USER_ID, session.sessionId())).isEmpty();
        assertThat(messageRepository.listBySession(session.sessionId()))
                .extracting(SessionMessage::content)
                .doesNotContain("取消后不应保存");
    }

    @Test
    void final_commit_and_cancel_are_atomic_in_either_order() throws Exception {
        SessionRecord session = sessionService.create(USER_ID, "最终提交取消竞态");
        modelClient.actions(finalResponse("atomic-final"));
        CountDownLatch appendEntered = new CountDownLatch(1);
        CountDownLatch releaseAppend = new CountDownLatch(1);
        doAnswer(invocation -> {
            if ("ASSISTANT".equals(invocation.getArgument(2))
                    && "atomic-final".equals(invocation.getArgument(3))) {
                appendEntered.countDown();
                awaitRelease(releaseAppend);
            }
            return invocation.callRealMethod();
        }).when(messageRepository).append(anyString(), anyString(), anyString(), anyString(), any());
        ExecutorService executor = Executors.newFixedThreadPool(2);
        RecordingSink sink = new RecordingSink(false);
        Future<TaskResult> execution = executor.submit(() -> runtime.start(
                command(session, "请完成 Lua 最终原子提交任务"), sink));

        AgentTask cancelled = null;
        Future<AgentTask> cancellation;
        try {
            assertThat(appendEntered.await(5, TimeUnit.SECONDS)).isTrue();
            cancellation = executor.submit(() -> runtime.cancel(new CancelTask(sink.taskId(), session.sessionId())));
            try {
                cancelled = cancellation.get(1, TimeUnit.SECONDS);
            } catch (TimeoutException expectedWhenFinalOwnsTransaction) {
                // The final transaction won; cancellation must fail after COMPLETED is visible.
            }
        } finally {
            releaseAppend.countDown();
        }

        try {
            if (cancelled != null) {
                try {
                    execution.get(5, TimeUnit.SECONDS);
                } catch (ExecutionException ignored) {
                    // Cancellation fencing may reject the old completion.
                }
                assertThat(taskStore.getOwned(sink.taskId(), session.sessionId()).state())
                        .isEqualTo(TaskState.CANCELLED);
                assertThat(messageRepository.listBySession(session.sessionId()))
                        .extracting(SessionMessage::content).doesNotContain("atomic-final");
                assertThat(turnStore.loadTurns(USER_ID, session.sessionId())).isEmpty();
                assertThat(jdbcTemplate.queryForObject("""
                        SELECT COUNT(*) FROM task_checkpoint WHERE task_id = ? AND state = 'COMPLETED'
                        """, Integer.class, sink.taskId())).isZero();
            } else {
                assertThat(execution.get(5, TimeUnit.SECONDS).state()).isEqualTo(TaskState.COMPLETED);
                assertThat(messageRepository.listBySession(session.sessionId()))
                        .extracting(SessionMessage::content).contains("atomic-final");
                assertThat(turnStore.loadTurns(USER_ID, session.sessionId())).hasSize(1);
                assertThatThrownBy(cancellation::get).hasRootCauseInstanceOf(IllegalStateException.class);
            }
        } finally {
            releaseAppend.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void expired_running_has_one_claimant_and_fences_old_owner() throws Exception {
        SessionRecord session = sessionService.create(USER_ID, "失租恢复");
        modelClient.actions(new AgentModelResponse(List.of(
                tool("recording_write", "old-owner-must-not-run").actions().get(0),
                finalResponse("旧 owner 不应完成").actions().get(0)), null));
        modelClient.actions(finalResponse("stale-recovered"));
        CountDownLatch oldEntered = new CountDownLatch(1);
        CountDownLatch releaseOld = new CountDownLatch(1);
        CountDownLatch recoveryEntered = new CountDownLatch(1);
        CountDownLatch releaseRecovery = new CountDownLatch(1);
        modelClient.blockNextAction(oldEntered, releaseOld);
        ExecutorService executor = Executors.newFixedThreadPool(3);
        RecordingSink oldSink = new RecordingSink(false);
        Future<TaskResult> oldExecution = executor.submit(() -> runtime.start(
                command(session, "请完成 Lua 崩溃恢复任务"), oldSink));

        try {
            assertThat(oldEntered.await(5, TimeUnit.SECONDS)).isTrue();
            String oldOwner = jdbcTemplate.queryForObject(
                    "SELECT execution_owner FROM agent_task WHERE task_id = ?", String.class, oldSink.taskId());
            Long oldVersion = jdbcTemplate.queryForObject(
                    "SELECT execution_version FROM agent_task WHERE task_id = ?", Long.class, oldSink.taskId());
            assertThat(oldOwner).isNotBlank();
            jdbcTemplate.update("""
                    UPDATE agent_task SET execution_lease_expires_at =
                        DATE_SUB(CURRENT_TIMESTAMP(6), INTERVAL 1 SECOND)
                    WHERE task_id = ?
                    """, oldSink.taskId());
            modelClient.blockNextAction(recoveryEntered, releaseRecovery);
            Future<TaskResult> recovery = executor.submit(() -> runtime.resume(
                    new ResumeTask(oldSink.taskId(), session.sessionId()), new RecordingSink(false)));
            assertThat(recoveryEntered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<TaskResult> competitor = executor.submit(() -> runtime.resume(
                    new ResumeTask(oldSink.taskId(), session.sessionId()), new RecordingSink(false)));
            assertThatThrownBy(() -> competitor.get(1, TimeUnit.SECONDS))
                    .hasRootCauseInstanceOf(IllegalStateException.class);
            releaseRecovery.countDown();
            assertThat(recovery.get(5, TimeUnit.SECONDS).content()).isEqualTo("stale-recovered");
            String newOwner = jdbcTemplate.queryForObject(
                    "SELECT execution_owner FROM agent_task WHERE task_id = ?", String.class, oldSink.taskId());
            Long newVersion = jdbcTemplate.queryForObject(
                    "SELECT execution_version FROM agent_task WHERE task_id = ?", Long.class, oldSink.taskId());
            assertThat(newOwner).isNotEqualTo(oldOwner);
            assertThat(newVersion).isEqualTo(oldVersion + 1);
            releaseOld.countDown();
            assertThatThrownBy(oldExecution::get).hasRootCauseInstanceOf(IllegalStateException.class);
            assertThat(writeTool.values).isEmpty();
        } finally {
            releaseOld.countDown();
            releaseRecovery.countDown();
            try {
                oldExecution.get(5, TimeUnit.SECONDS);
            } catch (ExecutionException ignored) {
                // Expected once the replacement owner fences the old execution.
            }
            executor.shutdownNow();
        }
    }

    @Test
    void stale_recovery_does_not_replay_claimed_write() throws Exception {
        SessionRecord session = sessionService.create(USER_ID, "已发起写入恢复");
        modelClient.actions(new AgentModelResponse(List.of(
                tool("recording_write", "write-only-once").actions().get(0),
                finalResponse("不应自动完成").actions().get(0)), null));
        CountDownLatch writeEntered = new CountDownLatch(1);
        CountDownLatch releaseWrite = new CountDownLatch(1);
        writeTool.blockNextExecution(writeEntered, releaseWrite);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        RecordingSink oldSink = new RecordingSink(false);
        Future<TaskResult> oldExecution = executor.submit(() -> runtime.start(
                command(session, "请完成 Lua 写入失租任务"), oldSink));

        try {
            assertThat(writeEntered.await(5, TimeUnit.SECONDS)).isTrue();
            jdbcTemplate.update("""
                    UPDATE agent_task SET execution_lease_expires_at =
                        DATE_SUB(CURRENT_TIMESTAMP(6), INTERVAL 1 SECOND)
                    WHERE task_id = ?
                    """, oldSink.taskId());
            TaskResult recovered = runtime.resume(new ResumeTask(oldSink.taskId(), session.sessionId()),
                    new RecordingSink(false));
            assertThat(recovered.state()).isEqualTo(TaskState.SUSPENDED);
            assertThat(recovered.content()).contains("完成状态未知");
        } finally {
            releaseWrite.countDown();
            try {
                oldExecution.get(5, TimeUnit.SECONDS);
            } catch (ExecutionException ignored) {
                // The stale writer cannot checkpoint after the replacement owner claims the task.
            }
            executor.shutdownNow();
        }
        assertThat(writeTool.values).containsExactly("write-only-once");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM agent_write_step WHERE task_id = ? AND step_index = 1",
                Integer.class, oldSink.taskId())).isEqualTo(1);
        assertThat(messageRepository.listBySession(session.sessionId()))
                .extracting(SessionMessage::content).doesNotContain("不应自动完成");
    }

    @Test
    void write_without_confirmed_document_is_blocked_and_reported_to_model() {
        SessionRecord session = sessionService.create(USER_ID, "未确认写入");
        seedConfirmedDocument = false;
        modelClient.actions(tool("recording_write", "must-not-run"));
        modelClient.actions(finalResponse("已说明限制"));
        RecordingSink sink = new RecordingSink(false);

        TaskResult result = runtime.start(command(session, "请完成 Lua 写入"), sink);

        assertThat(result.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(writeTool.values).isEmpty();
        assertThat(modelClient.prompts.get(1)).contains("DOCUMENT_CONFIRMATION_REQUIRED");
    }

    @Test
    void write_ask_waits_for_permission_and_approval_continues_the_same_step() {
        SessionRecord session = sessionService.create(USER_ID, "权限等待");
        toolRegistry.register(ToolDefinition.of(writeTool.name(), ToolPermission.WRITE));
        modelClient.actions(tool("recording_write", "approved-once"));
        modelClient.actions(finalResponse("批准后完成"));

        TaskResult waiting = runtime.start(command(session, "请完成 Lua 写入"), new RecordingSink(false));

        assertThat(waiting.state()).isEqualTo(TaskState.WAITING_CONFIRM);
        assertThat(waiting.waitReason()).isEqualTo(WaitReason.PERMISSION);
        assertThat(writeTool.values).isEmpty();
        int step = taskStore.getOwned(waiting.taskId(), session.sessionId()).currentStep();
        String stepId = "step-" + step;

        TaskResult completed = runtime.confirmPermission(
                new ConfirmPermission(waiting.taskId(), session.sessionId(), stepId), new RecordingSink(false));

        assertThat(completed.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(writeTool.values).containsExactly("approved-once");
        assertThat(writeTool.stepIds).containsExactly(stepId);
        assertThat(modelClient.prompts).hasSize(2);
    }

    @Test
    void permission_denied_result_is_fed_back_to_model_without_execution() {
        SessionRecord session = sessionService.create(USER_ID, "权限拒绝");
        toolRegistry.register(ToolDefinition.of(writeTool.name(), ToolPermission.WRITE).denyFor(USER_ID));
        modelClient.actions(tool("recording_write", "denied"));
        modelClient.actions(finalResponse("权限被拒绝"));

        TaskResult result = runtime.start(command(session, "请完成 Lua 写入"), new RecordingSink(false));

        assertThat(result.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(writeTool.values).isEmpty();
        assertThat(modelClient.prompts.get(1)).contains("PERMISSION_DENIED");
    }

    private StartTask command(SessionRecord session, String message) {
        return new StartTask(session.sessionId(), "CHAT", message, "script", null, "runtime-project");
    }

    private int memoryJobCount(String sessionId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM memory_extraction_job WHERE session_id = ?", Integer.class, sessionId);
        return count == null ? 0 : count;
    }

    private static AgentModelResponse ask(String question) {
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.ASK_USER, "ask_user",
                JsonNodeFactory.instance.objectNode().put("question", question), question)), null);
    }

    private static AgentModelResponse knowledge(String query) {
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.KNOWLEDGE_SEARCH, "knowledge_search",
                JsonNodeFactory.instance.objectNode().put("query", query).put("version", "2.0"), null)), null);
    }

    private static AgentModelResponse tool(String name, String value) {
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.TOOL_CALL, name,
                JsonNodeFactory.instance.objectNode().put("value", value), null)), null);
    }

    private static AgentModelResponse finalResponse(String content) {
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.FINAL_RESPONSE,
                null, null, content)), null);
    }

    private static KnowledgeResult knowledge(String context, String docId) {
        return new KnowledgeResult(List.of(new KnowledgeSource(1, docId, 2, 1, context,
                "artifact-" + docId, 1.0, docId + ".pdf")), context, false, KnowledgeResult.HIGH);
    }

    private static RuntimeException invalidProtocol() {
        try {
            new AgentActionParser(new ObjectMapper()).parse(JsonNodeFactory.instance.objectNode(), List.of());
            throw new AssertionError("invalid protocol unexpectedly parsed");
        } catch (AgentActionParser.ParseException ex) {
            return ex;
        }
    }

    private static void awaitRelease(CountDownLatch release) {
        try {
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("timed out waiting to release test hook");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while waiting for test hook", ex);
        }
    }

    @TestConfiguration
    static class RuntimeTestConfiguration {

        @Bean
        @Primary
        ScriptedModelClient scriptedModelClient() {
            return new ScriptedModelClient();
        }

        @Bean
        RecordingWriteTool recordingWriteTool(ObjectMapper objectMapper) {
            return new RecordingWriteTool(objectMapper);
        }

        @Bean
        @Primary
        InMemoryHistoricalEventStore inMemoryHistoricalEventStore() {
            return new InMemoryHistoricalEventStore();
        }
    }

    static class ScriptedModelClient implements ModelClient {
        private final Queue<Object> actionResponses = new ArrayDeque<>();
        private final Queue<String> textResponses = new ArrayDeque<>();
        private final List<String> prompts = new ArrayList<>();
        private volatile CountDownLatch actionEntered;
        private volatile CountDownLatch actionRelease;

        void actions(AgentModelResponse response) {
            actionResponses.add(response);
        }

        void failures(RuntimeException... failures) {
            actionResponses.addAll(List.of(failures));
        }

        void blockNextAction(CountDownLatch entered, CountDownLatch release) {
            actionEntered = entered;
            actionRelease = release;
        }

        void reset() {
            actionResponses.clear();
            textResponses.clear();
            prompts.clear();
            actionEntered = null;
            actionRelease = null;
        }

        @Override
        public AgentModelResponse completeActions(AgentModelRequest request) {
            prompts.add(request.prompt());
            Object response = actionResponses.poll();
            CountDownLatch entered = actionEntered;
            CountDownLatch release = actionRelease;
            actionEntered = null;
            actionRelease = null;
            if (entered != null) {
                entered.countDown();
                awaitRelease(release);
            }
            if (response == null) {
                throw new AssertionError("no scripted action response");
            }
            if (response instanceof RuntimeException failure) {
                throw failure;
            }
            return (AgentModelResponse) response;
        }

        @Override
        public Completion complete(String prompt, String imageDataUrl) {
            String content = textResponses.isEmpty() ? "{\"memories\":[]}" : textResponses.poll();
            return new Completion(content, new Usage(1L, 1L, 2L, BigDecimal.ZERO));
        }

        @Override
        public Completion complete(String prompt) {
            return complete(prompt, null);
        }
    }

    static class RecordingWriteTool implements AgentTool {
        private final ObjectMapper objectMapper;
        private final List<String> values = new ArrayList<>();
        private final List<String> stepIds = new ArrayList<>();
        private volatile CountDownLatch executionEntered;
        private volatile CountDownLatch executionRelease;

        RecordingWriteTool(ObjectMapper objectMapper) {
            this.objectMapper = objectMapper;
        }

        void blockNextExecution(CountDownLatch entered, CountDownLatch release) {
            executionEntered = entered;
            executionRelease = release;
        }

        void reset() {
            values.clear();
            stepIds.clear();
            executionEntered = null;
            executionRelease = null;
        }

        @Override
        public String name() {
            return "recording_write";
        }

        @Override
        public ToolPermission permission() {
            return ToolPermission.WRITE;
        }

        @Override
        public JsonNode inputSchema() {
            return objectMapper.createObjectNode()
                    .put("type", "object")
                    .set("properties", objectMapper.createObjectNode()
                            .set("value", objectMapper.createObjectNode().put("type", "string")));
        }

        @Override
        public Duration timeout() {
            return Duration.ofSeconds(5);
        }

        @Override
        public ToolResult execute(ToolCommand command, ToolExecutionContext context) {
            String value = command.arguments().path("value").asText();
            CountDownLatch entered = executionEntered;
            CountDownLatch release = executionRelease;
            executionEntered = null;
            executionRelease = null;
            if (entered != null) {
                entered.countDown();
                awaitRelease(release);
            }
            values.add(value);
            stepIds.add(command.stepId());
            return new ToolResult(ToolResult.Status.OK, "recorded:" + value,
                    objectMapper.createObjectNode().put("value", value), null);
        }
    }

    static class InMemoryHistoricalEventStore implements HistoricalEventStore {
        private final List<HistoricalEvent> savedParents = new ArrayList<>();

        void reset() {
            savedParents.clear();
        }

        @Override
        public void saveParentWithChildren(HistoricalEvent parent, List<HistoricalEvent> children,
                                           List<float[]> childVectors) {
            savedParents.add(parent);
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
        private final boolean disconnectOnDelta;
        private final List<String> names = new ArrayList<>();
        private final StringBuilder deltaText = new StringBuilder();
        private final CountDownLatch deltaEntered;
        private final CountDownLatch releaseDelta;
        private volatile String taskId;

        RecordingSink(boolean disconnectOnDelta) {
            this(disconnectOnDelta, null, null);
        }

        RecordingSink(boolean disconnectOnDelta, CountDownLatch deltaEntered, CountDownLatch releaseDelta) {
            this.disconnectOnDelta = disconnectOnDelta;
            this.deltaEntered = deltaEntered;
            this.releaseDelta = releaseDelta;
        }

        @Override
        public boolean emit(String eventName, Object payload) {
            names.add(eventName);
            if ("meta".equals(eventName) && payload instanceof Map<?, ?> values) {
                taskId = (String) values.get("taskId");
            }
            if ("delta".equals(eventName) && payload instanceof Map<?, ?> values) {
                deltaText.append(values.get("text"));
                if (deltaEntered != null) {
                    deltaEntered.countDown();
                    awaitRelease(releaseDelta);
                }
                return !disconnectOnDelta;
            }
            return true;
        }

        String taskId() {
            return taskId;
        }

        List<String> names() {
            return names;
        }

        String deltaText() {
            return deltaText.toString();
        }
    }
}
