package com.dimension.codeassistant.observability;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.dimension.codeassistant.agent.task.AgentTaskView;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import org.springframework.stereotype.Service;

/**
 * 执行回放：只读查询真实 trace_event，不做额外写入，旁路不阻塞主链路。
 */
@Service
public class TraceQueryService {

    private final EventRepository eventRepository;
    private final AgentTaskStore taskStore;

    public TraceQueryService(EventRepository eventRepository, AgentTaskStore taskStore) {
        this.eventRepository = eventRepository;
        this.taskStore = taskStore;
    }

    public ExecutionTrace query(String sessionId) {
        List<TraceEvent> events = eventRepository.findBySessionId(sessionId);
        List<ExecutionTrace.TraceStep> steps = new ArrayList<>();
        List<ExecutionTrace.ToolCall> toolCalls = new ArrayList<>();
        long total = 0L;
        for (TraceEvent event : events) {
            steps.add(new ExecutionTrace.TraceStep(
                    event.eventId(), event.traceId(), event.turnId(), event.stage(), event.method(),
                    event.result(), event.errorCode(), event.durationMs()));
            total += event.durationMs();
            if (isToolCall(event)) {
                toolCalls.add(new ExecutionTrace.ToolCall(
                        event.eventId(), event.turnId(), event.method(), event.result(), event.durationMs()));
            }
        }
        return new ExecutionTrace(sessionId, steps, toolCalls, total);
    }

    private boolean isToolCall(TraceEvent event) {
        return "TOOL_CALL".equals(event.stage())
                || "apply_patch".equals(event.method())
                || event.method().startsWith("tool:");
    }

    /**
     * 增量暴露当前活跃任务的事件流（agent_task_event），仅读不写；
     * 不改变 {@link #query(String)} 默认响应。会话无活跃任务时返回空视图。
     */
    public TaskEventView queryTaskEvents(String sessionId) {
        Optional<AgentTaskView> view = taskStore.currentView(sessionId);
        if (view.isEmpty()) {
            return new TaskEventView(sessionId, null, List.of());
        }
        String taskId = view.get().task().taskId();
        return new TaskEventView(sessionId, taskId, taskStore.events(taskId));
    }

    /** 按任务回放事件流（含已终态任务），用于事后诊断，不改变默认追踪响应。 */
    public TaskEventView queryTaskEventsByTask(String taskId) {
        return new TaskEventView(null, taskId, taskStore.events(taskId));
    }
}
