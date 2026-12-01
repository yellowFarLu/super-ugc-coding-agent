package com.dimension.codeassistant.clarify;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 澄清次数仓储（真实 MySQL）。同一会话的计数在任务成功/无需澄清时重置。
 */
@Repository
public class ClarifyAttemptRepository {

    private final JdbcTemplate jdbcTemplate;

    public ClarifyAttemptRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public int current(String sessionId) {
        Integer value = jdbcTemplate.query("SELECT attempts FROM clarify_attempt WHERE session_id = ?",
                rs -> rs.next() ? rs.getInt(1) : null, sessionId);
        return value == null ? 0 : value;
    }

    public int increment(String sessionId) {
        jdbcTemplate.update("""
                INSERT INTO clarify_attempt (session_id, attempts) VALUES (?, 1)
                ON DUPLICATE KEY UPDATE attempts = attempts + 1
                """, sessionId);
        return current(sessionId);
    }

    public void reset(String sessionId) {
        jdbcTemplate.update("DELETE FROM clarify_attempt WHERE session_id = ?", sessionId);
    }

    public String pendingMessage(String sessionId) {
        return jdbcTemplate.query("SELECT pending_message FROM clarify_attempt WHERE session_id = ?",
                rs -> rs.next() ? rs.getString(1) : null, sessionId);
    }

    public void savePending(String sessionId, String message) {
        jdbcTemplate.update("""
                INSERT INTO clarify_attempt (session_id, attempts, pending_message) VALUES (?, 1, ?)
                ON DUPLICATE KEY UPDATE attempts = attempts + 1, pending_message = VALUES(pending_message)
                """, sessionId, message);
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM clarify_attempt");
    }
}
