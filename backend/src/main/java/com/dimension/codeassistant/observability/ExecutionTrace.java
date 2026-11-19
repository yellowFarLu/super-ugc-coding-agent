package com.dimension.codeassistant.observability;

import java.util.List;

/**
 * 一次会话的执行路径：按 seq 排序的步骤与其中的工具调用链。
 */
public record ExecutionTrace(
        String sessionId,
        List<TraceStep> steps,
        List<ToolCall> toolCalls,
        long totalDurationMs) {

    public ExecutionTrace {
        steps = List.copyOf(steps == null ? List.of() : steps);
        toolCalls = List.copyOf(toolCalls == null ? List.of() : toolCalls);
    }

    public record TraceStep(
            String eventId,
            String traceId,
            String turnId,
            String stage,
            String method,
            String result,
            String errorCode,
            long durationMs) {
    }

    public record ToolCall(
            String eventId,
            String turnId,
            String tool,
            String result,
            long durationMs) {
    }
}
