package com.dimension.codeassistant.agent.task;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import com.dimension.codeassistant.taskplan.TaskEvent;

public interface AgentTaskStore {

    AgentTask create(String taskId, String sessionId, String userId, String source, String originalRequest);

    AgentTask getOwned(String taskId, String sessionId);

    Optional<AgentTask> findActive(String sessionId);

    <T> T withSessionLock(String sessionId, Supplier<T> action);

    AgentTask transition(String taskId, TaskEvent event, WaitReason reason, int currentStep);

    void appendEvent(AgentTaskEvent event);

    List<AgentTaskEvent> events(String taskId);

    Optional<AgentTaskView> currentView(String sessionId);
}
