package com.dimension.codeassistant.compliance;

import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import com.dimension.codeassistant.observability.Digests;
import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 写操作分级授权：DANGER 工具必须二次授权；审批与审计同事务，审计失败即回滚、不放行。
 */
@Service
public class ApprovalService {

    private final ApprovalTicketRepository tickets;
    private final AuditLogger auditLogger;

    public ApprovalService(ApprovalTicketRepository tickets, AuditLogger auditLogger) {
        this.tickets = tickets;
        this.auditLogger = auditLogger;
    }

    @Transactional
    public ApprovalResult request(String userId, ToolDefinition tool, Map<String, Object> args) {
        requireText(userId, "userId");
        String digest = digest(args);
        if (tool.permission() != ToolPermission.DANGER) {
            return new ApprovalResult(true, false, null, "tool does not require approval");
        }
        String ticketId = newId();
        ApprovalTicket ticket = new ApprovalTicket(
                ticketId, userId, tool.name(), digest, "PENDING", Instant.now(), null);
        tickets.insert(ticket);
        auditLogger.log(new AuditEvent(
                newId(), ticketId, userId, tool.name(), "APPROVAL_REQUESTED", digest, "PENDING", "DANGER_TOOL"));
        return new ApprovalResult(false, true, ticketId, "dangerous tool requires approval");
    }

    @Transactional
    public ApprovalResult approve(String userId, String ticketId) {
        ApprovalTicket ticket = tickets.find(ticketId)
                .orElseThrow(() -> new IllegalArgumentException("unknown ticket: " + ticketId));
        if (!ticket.userId().equals(userId)) {
            throw new IllegalArgumentException("ticket not owned by user: " + ticketId);
        }
        if (!"PENDING".equals(ticket.status())) {
            throw new IllegalStateException("ticket is not pending: " + ticketId);
        }
        auditLogger.log(new AuditEvent(
                newId(), ticketId, userId, ticket.toolName(), "APPROVED",
                ticket.argsDigest(), "APPROVED", "SECOND_FACTOR"));
        if (!tickets.markApproved(ticketId, userId)) {
            throw new IllegalStateException("ticket state changed: " + ticketId);
        }
        return new ApprovalResult(true, false, ticketId, "approved");
    }

    /**
     * 执行前的硬门禁：未审批、审批人不符或参数变化都必须拒绝。
     */
    public void requireApproved(String userId, String ticketId, ToolDefinition tool, Map<String, Object> args) {
        if (tool.permission() != ToolPermission.DANGER) {
            return;
        }
        if (ticketId == null || ticketId.isBlank()) {
            throw new ApprovalRequiredException("dangerous tool requires an approval ticket");
        }
        ApprovalTicket ticket = tickets.find(ticketId)
                .orElseThrow(() -> new ApprovalRequiredException("unknown approval ticket: " + ticketId));
        if (!ticket.userId().equals(userId)
                || !"APPROVED".equals(ticket.status())
                || !ticket.toolName().equals(tool.name())
                || !ticket.argsDigest().equals(digest(args))) {
            throw new ApprovalRequiredException("approval invalid for tool " + tool.name());
        }
    }

    private String digest(Map<String, Object> args) {
        Map<String, Object> ordered = new TreeMap<>(args == null ? Map.of() : args);
        return Digests.sha256Prefix(ordered.toString());
    }

    private void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    private String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
