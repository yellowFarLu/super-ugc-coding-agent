package com.dimension.codeassistant.observability;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 一次可观测行为事件。所有字段均为真实链路产生，禁止填充占位值。
 */
public record TraceEvent(
        String eventId,
        String traceId,
        String sessionId,
        String turnId,
        String stage,
        String method,
        String inputDigest,
        String outputDigest,
        long durationMs,
        String result,
        String errorCode,
        Long inputTokens,
        Long outputTokens,
        Long totalTokens,
        BigDecimal estimatedCostYuan) {

    public TraceEvent(String eventId, String traceId, String sessionId, String turnId, String stage, String method,
                      String inputDigest, String outputDigest, long durationMs, String result, String errorCode) {
        this(eventId, traceId, sessionId, turnId, stage, method, inputDigest, outputDigest,
                durationMs, result, errorCode, null, null, null, null);
    }

    public TraceEvent {
        requireText(eventId, "eventId");
        requireText(traceId, "traceId");
        requireText(sessionId, "sessionId");
        requireText(turnId, "turnId");
        requireText(stage, "stage");
        requireText(method, "method");
        requireText(result, "result");
        if (durationMs < 0) {
            throw new IllegalArgumentException("durationMs must be >= 0");
        }
    }

    private static void requireText(String value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
