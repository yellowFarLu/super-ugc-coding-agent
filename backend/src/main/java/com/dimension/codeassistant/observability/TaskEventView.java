package com.dimension.codeassistant.observability;

import java.util.List;

import com.dimension.codeassistant.agent.task.AgentTaskEvent;

/**
 * 任务事件增量视图：旁路暴露 agent_task_event，不改变 {@link ExecutionTrace} 默认响应。
 * 记忆事件仅含数量/截断/降级原因，不含正文（由写入侧保证）。
 */
public record TaskEventView(
        String sessionId,
        String taskId,
        List<AgentTaskEvent> events) {

    public TaskEventView {
        events = List.copyOf(events == null ? List.of() : events);
    }
}
