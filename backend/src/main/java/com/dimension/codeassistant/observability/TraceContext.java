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

    /** 供异步线程（如 SSE 流）复用请求级 trace 上下文。 */
    public static void bind(String traceId, String sessionId) {
        MDC.put(TRACE_ID, traceId);
        if (sessionId != null && !sessionId.isBlank()) {
            MDC.put(SESSION_ID, sessionId);
        }
    }

    /** 异步线程结束前清理，避免线程池复用串上下文。 */
    public static void clear() {
        MDC.remove(TRACE_ID);
        MDC.remove(SESSION_ID);
    }
}
