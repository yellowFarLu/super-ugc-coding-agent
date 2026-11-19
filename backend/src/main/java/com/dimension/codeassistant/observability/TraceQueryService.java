package com.dimension.codeassistant.observability;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Service;

/**
 * 执行回放：只读查询真实 trace_event，不做额外写入，旁路不阻塞主链路。
 */
@Service
public class TraceQueryService {

    private final EventRepository eventRepository;

    public TraceQueryService(EventRepository eventRepository) {
        this.eventRepository = eventRepository;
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
}
