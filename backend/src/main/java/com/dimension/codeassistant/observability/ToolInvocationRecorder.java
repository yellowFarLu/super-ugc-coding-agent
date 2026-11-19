package com.dimension.codeassistant.observability;

import java.util.UUID;

import org.springframework.stereotype.Component;

/**
 * 工具调用埋点记录器：工具真实执行结束后由工具调度层调用。
 */
@Component
public class ToolInvocationRecorder {

    private final EventPublisher publisher;

    public ToolInvocationRecorder(EventPublisher publisher) {
        this.publisher = publisher;
    }

    public void record(String turnId, String toolName, long durationMs, String result, String errorCode,
                       String inputDigest, String outputDigest) {
        String traceId = TraceContext.traceId();
        String sessionId = TraceContext.sessionId();
        if (traceId == null || sessionId == null) {
            throw new IllegalStateException("tool invocation must run inside a traced session");
        }
        publisher.publish(new TraceEvent(UUID.randomUUID().toString().replace("-", ""), traceId, sessionId,
                turnId, "TOOL_CALL", toolName, inputDigest, outputDigest, durationMs, result, errorCode));
    }
}
