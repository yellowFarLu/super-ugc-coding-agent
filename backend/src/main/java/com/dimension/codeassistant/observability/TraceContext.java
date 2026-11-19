package com.dimension.codeassistant.observability;

import org.slf4j.MDC;

/**
 * 请求级 trace 上下文（基于 MDC）。仅由 TraceFilter 写入与清理。
 */
public final class TraceContext {

    public static final String TRACE_ID = "traceId";
    public static final String SESSION_ID = "sessionId";
    public static final String TRACE_HEADER = "X-Trace-Id";
    public static final String SESSION_HEADER = "X-Session-Id";

    private TraceContext() {
    }

    public static String traceId() {
        return MDC.get(TRACE_ID);
    }

    public static String sessionId() {
        return MDC.get(SESSION_ID);
    }

    static void bind(String traceId, String sessionId) {
        MDC.put(TRACE_ID, traceId);
        if (sessionId != null && !sessionId.isBlank()) {
            MDC.put(SESSION_ID, sessionId);
        }
    }

    static void clear() {
        MDC.remove(TRACE_ID);
        MDC.remove(SESSION_ID);
    }
}
