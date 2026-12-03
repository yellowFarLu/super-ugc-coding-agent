package com.dimension.codeassistant.taskplan;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 长任务状态机。合法边集中声明，非法流转抛 IllegalStateTransitionException。
 */
public final class TaskStateMachine {

    private static final Map<TaskState, Map<TaskEvent, TaskState>> EDGES = buildEdges();

    private TaskStateMachine() {
    }

    public static TaskState transition(TaskState from, TaskEvent event) {
        Map<TaskEvent, TaskState> edges = EDGES.get(from);
        TaskState next = edges == null ? null : edges.get(event);
        if (next == null) {
            throw new IllegalStateTransitionException(from, event);
        }
        return next;
    }

    public static boolean isTerminal(TaskState state) {
        return state == TaskState.COMPLETED || state == TaskState.FAILED || state == TaskState.CANCELLED;
    }

    private static Map<TaskState, Map<TaskEvent, TaskState>> buildEdges() {
        Map<TaskState, Map<TaskEvent, TaskState>> edges = new EnumMap<>(TaskState.class);
        edges.put(TaskState.PENDING, edgesOf(
                Map.entry(TaskEvent.START, TaskState.RUNNING),
                Map.entry(TaskEvent.FAIL, TaskState.FAILED),
                Map.entry(TaskEvent.CANCEL, TaskState.CANCELLED)));
        edges.put(TaskState.RUNNING, edgesOf(
                Map.entry(TaskEvent.CLARIFY, TaskState.WAITING_CONFIRM),
                Map.entry(TaskEvent.SUSPEND, TaskState.SUSPENDED),
                Map.entry(TaskEvent.COMPLETE, TaskState.COMPLETED),
                Map.entry(TaskEvent.FAIL, TaskState.FAILED),
                Map.entry(TaskEvent.CANCEL, TaskState.CANCELLED)));
        edges.put(TaskState.WAITING_CONFIRM, edgesOf(
                Map.entry(TaskEvent.CONFIRM, TaskState.RUNNING),
                Map.entry(TaskEvent.CANCEL, TaskState.CANCELLED)));
        edges.put(TaskState.SUSPENDED, edgesOf(
                Map.entry(TaskEvent.RESUME, TaskState.RUNNING),
                Map.entry(TaskEvent.CANCEL, TaskState.CANCELLED)));
        return edges;
    }

    @SafeVarargs
    private static Map<TaskEvent, TaskState> edgesOf(Map.Entry<TaskEvent, TaskState>... entries) {
        Map<TaskEvent, TaskState> map = new EnumMap<>(TaskEvent.class);
        for (Map.Entry<TaskEvent, TaskState> entry : entries) {
            map.put(entry.getKey(), entry.getValue());
        }
        return map;
    }

    /**
     * 允许的事件集合，供前端/编排层展示可用操作。
     */
    public static Set<TaskEvent> allowedEvents(TaskState state) {
        Map<TaskEvent, TaskState> edges = EDGES.get(state);
        if (edges == null) {
            return EnumSet.noneOf(TaskEvent.class);
        }
        return EnumSet.copyOf(edges.keySet());
    }
}
