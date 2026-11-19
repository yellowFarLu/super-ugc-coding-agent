package com.dimension.codeassistant.compliance;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ApprovalTicketRepository {

    private final JdbcTemplate jdbcTemplate;

    public ApprovalTicketRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(ApprovalTicket ticket) {
        jdbcTemplate.update("""
                INSERT INTO approval_ticket (ticket_id, user_id, tool_name, args_digest, status)
                VALUES (?, ?, ?, ?, ?)
                """, ticket.ticketId(), ticket.userId(), ticket.toolName(), ticket.argsDigest(), ticket.status());
    }

    public Optional<ApprovalTicket> find(String ticketId) {
        List<ApprovalTicket> rows = jdbcTemplate.query("""
                SELECT ticket_id, user_id, tool_name, args_digest, status, created_at, approved_at
                FROM approval_ticket WHERE ticket_id = ?
                """, (rs, rowNum) -> new ApprovalTicket(
                rs.getString("ticket_id"),
                rs.getString("user_id"),
                rs.getString("tool_name"),
                rs.getString("args_digest"),
                rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("approved_at") == null ? null : rs.getTimestamp("approved_at").toInstant()),
                ticketId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public boolean markApproved(String ticketId, String userId) {
        return jdbcTemplate.update("""
                UPDATE approval_ticket SET status = 'APPROVED', approved_at = CURRENT_TIMESTAMP(6)
                WHERE ticket_id = ? AND user_id = ? AND status = 'PENDING'
                """, ticketId, userId) == 1;
    }

    public long count() {
        Long value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM approval_ticket", Long.class);
        return value == null ? 0L : value;
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM approval_ticket");
    }
}
