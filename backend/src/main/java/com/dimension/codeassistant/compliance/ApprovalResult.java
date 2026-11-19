package com.dimension.codeassistant.compliance;

public record ApprovalResult(
        boolean approved,
        boolean requiresApproval,
        String ticketId,
        String reason) {
}
