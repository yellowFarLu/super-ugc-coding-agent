package com.dimension.codeassistant.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.dimension.codeassistant.agent.runtime.AnswerQuestion;
import com.dimension.codeassistant.agent.runtime.ResponseSink;
import com.dimension.codeassistant.agent.runtime.StartTask;
import com.dimension.codeassistant.agent.runtime.TaskResult;
import com.dimension.codeassistant.agent.runtime.UnifiedAgentRuntime;
import com.dimension.codeassistant.agent.task.AgentTask;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.agent.task.WaitReason;
import com.dimension.codeassistant.context.ProjectContextService;
import com.dimension.codeassistant.observability.EventPublisher;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionRepository;
import com.dimension.codeassistant.taskplan.TaskState;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;

class AssistantChatServiceRoutingTest {

    private static final String SESSION = "session-routing";

    private UnifiedAgentRuntime runtime;
    private AgentTaskStore taskStore;
    private SessionRepository sessions;
    private AssistantChatService service;

    @BeforeEach
    void setUp() {
        runtime = mock(UnifiedAgentRuntime.class);
        taskStore = mock(AgentTaskStore.class);
        sessions = mock(SessionRepository.class);
        service = new AssistantChatService(runtime, taskStore, mock(EventPublisher.class), sessions,
                mock(ProjectContextService.class));
        when(sessions.find(SESSION)).thenReturn(Optional.of(new SessionRecord(SESSION, "u1", "t", "ACTIVE",
                Instant.now(), Instant.now())));
        when(taskStore.withSessionLock(eq(SESSION), any())).thenAnswer((Answer<Object>) invocation ->
                ((Supplier<?>) invocation.getArgument(1)).get());
        TraceContext.bind("trace-routing", null);
    }

    @AfterEach
    void tearDown() {
        TraceContext.clear();
    }

    @Test
    void active_task_conflict_retries_once_and_routes_to_waiting_question() {
        AgentTask waiting = task(TaskState.WAITING_CONFIRM, WaitReason.QUESTION);
        when(taskStore.findActive(SESSION)).thenReturn(Optional.empty(), Optional.of(waiting));
        when(runtime.start(any(StartTask.class), any(ResponseSink.class)))
                .thenThrow(new IllegalStateException("active task already exists for session: " + SESSION));
        when(runtime.answer(any(AnswerQuestion.class), any(ResponseSink.class)))
                .thenReturn(new TaskResult("t1", "turn-1", TaskState.COMPLETED, null, "回答已处理",
                        List.of(), null, null));

        ChatResponse response = service.handle(new ChatRequest(SESSION, "2.0 修改角色", null, null));

        assertThat(response.content()).isEqualTo("回答已处理");
        assertThat(response.taskId()).isEqualTo("t1");
        verify(runtime, times(1)).start(any(StartTask.class), any(ResponseSink.class));
        verify(runtime, times(1)).answer(any(AnswerQuestion.class), any(ResponseSink.class));
    }

    @Test
    void active_task_conflict_retry_to_suspended_returns_conflict_without_second_start() {
        when(taskStore.findActive(SESSION)).thenReturn(Optional.empty(),
                Optional.of(task(TaskState.SUSPENDED, null)));
        when(runtime.start(any(StartTask.class), any(ResponseSink.class)))
                .thenThrow(new IllegalStateException("active task already exists for session: " + SESSION));

        assertThatThrownBy(() -> service.handle(new ChatRequest(SESSION, "再试一次", null, null)))
                .isInstanceOfSatisfying(ChatRequestException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo("TASK_SUSPENDED"));
        verify(runtime, times(1)).start(any(StartTask.class), any(ResponseSink.class));
        verify(runtime, never()).answer(any(AnswerQuestion.class), any(ResponseSink.class));
    }

    @Test
    void double_active_conflict_returns_task_conflict_instead_of_server_error() {
        when(taskStore.findActive(SESSION)).thenReturn(Optional.empty());
        when(runtime.start(any(StartTask.class), any(ResponseSink.class)))
                .thenThrow(new IllegalStateException("active task already exists for session: " + SESSION));

        assertThatThrownBy(() -> service.handle(new ChatRequest(SESSION, "并发消息", null, null)))
                .isInstanceOfSatisfying(ChatRequestException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo("TASK_CONFLICT"));
        verify(runtime, times(2)).start(any(StartTask.class), any(ResponseSink.class));
    }

    @Test
    void suspended_active_task_returns_conflict_without_cancel_or_start() {
        when(taskStore.findActive(SESSION)).thenReturn(Optional.of(task(TaskState.SUSPENDED, null)));

        assertThatThrownBy(() -> service.handle(new ChatRequest(SESSION, "新消息", null, null)))
                .isInstanceOfSatisfying(ChatRequestException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo("TASK_SUSPENDED"));
        verifyNoInteractions(runtime);
    }

    @Test
    void permission_active_task_returns_conflict_without_cancel_or_start() {
        when(taskStore.findActive(SESSION)).thenReturn(Optional.of(
                task(TaskState.WAITING_CONFIRM, WaitReason.PERMISSION)));

        assertThatThrownBy(() -> service.handle(new ChatRequest(SESSION, "确认", null, null)))
                .isInstanceOfSatisfying(ChatRequestException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo("TASK_WAITING_PERMISSION"));
        verifyNoInteractions(runtime);
    }

    @Test
    void running_active_task_returns_conflict_without_cancel_or_start() {
        when(taskStore.findActive(SESSION)).thenReturn(Optional.of(task(TaskState.RUNNING, null)));

        assertThatThrownBy(() -> service.handle(new ChatRequest(SESSION, "新消息", null, null)))
                .isInstanceOfSatisfying(ChatRequestException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo("TASK_RUNNING"));
        verifyNoInteractions(runtime);
    }

    @Test
    void anonymous_user_id_is_stable_and_bounded() {
        String longSession = "s".repeat(200);

        String userId = AssistantChatService.anonymousUserId(longSession);

        assertThat(userId).startsWith("anonymous-").hasSizeLessThanOrEqualTo(64);
        assertThat(AssistantChatService.anonymousUserId(longSession)).isEqualTo(userId);
        assertThat(AssistantChatService.anonymousUserId("short")).isNotEqualTo(userId);
    }

    private static AgentTask task(TaskState state, WaitReason waitReason) {
        return new AgentTask("t1", SESSION, "u1", "CHAT", state, waitReason, 0, null, true,
                Instant.now(), Instant.now(), null);
    }
}
