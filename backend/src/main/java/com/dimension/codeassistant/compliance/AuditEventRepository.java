package com.dimension.codeassistant.compliance;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AuditEventRepository {

    private final JdbcTemplate jdbcTemplate;

    public AuditEventRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(AuditEvent event) {
        jdbcTemplate.update("""
                INSERT INTO audit_event
                    (event_id, ticket_id, user_id, tool_name, action, args_digest, result, rule)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, event.eventId(), event.ticketId(), event.userId(), event.toolName(),
                event.action(), event.argsDigest(), event.result(), event.rule());
    }

    public List<AuditEvent> listByUser(String userId) {
        return jdbcTemplate.query("""
                SELECT event_id, ticket_id, user_id, tool_name, action, args_digest, result, rule
                FROM audit_event WHERE user_id = ? ORDER BY created_at DESC
                """, (rs, rowNum) -> new AuditEvent(
                rs.getString("event_id"),
                rs.getString("ticket_id"),
                rs.getString("user_id"),
                rs.getString("tool_name"),
                rs.getString("action"),
                rs.getString("args_digest"),
                rs.getString("result"),
                rs.getString("rule")), userId);
    }

    public long count() {
        Long value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM audit_event", Long.class);
        return value == null ? 0L : value;
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM audit_event");
    }
}
