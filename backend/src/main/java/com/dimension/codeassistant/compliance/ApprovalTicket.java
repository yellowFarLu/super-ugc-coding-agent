package com.dimension.codeassistant.compliance;

import java.time.Instant;

public record ApprovalTicket(
        String ticketId,
        String userId,
        String toolName,
        String argsDigest,
        String status,
        Instant createdAt,
        Instant approvedAt) {
}
