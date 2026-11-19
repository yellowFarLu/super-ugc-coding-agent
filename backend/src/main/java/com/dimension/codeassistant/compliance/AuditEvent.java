package com.dimension.codeassistant.compliance;

public record AuditEvent(
        String eventId,
        String ticketId,
        String userId,
        String toolName,
        String action,
        String argsDigest,
        String result,
        String rule) {
}
