package com.dimension.codeassistant.session;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class SessionRepository {

    private final JdbcTemplate jdbcTemplate;

    public SessionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(SessionRecord session) {
        jdbcTemplate.update("""
                INSERT INTO chat_session (session_id, user_id, title, status)
                VALUES (?, ?, ?, ?)
                """, session.sessionId(), session.userId(), session.title(), session.status());
    }

    public Optional<SessionRecord> find(String sessionId) {
        List<SessionRecord> rows = jdbcTemplate.query("""
                SELECT session_id, user_id, title, status, created_at, updated_at
                FROM chat_session WHERE session_id = ?
                """, (rs, rowNum) -> map(rs), sessionId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public List<SessionRecord> listActive(String userId) {
        return jdbcTemplate.query("""
                SELECT session_id, user_id, title, status, created_at, updated_at
                FROM chat_session WHERE user_id = ? AND status = 'ACTIVE'
                ORDER BY updated_at DESC
                """, (rs, rowNum) -> map(rs), userId);
    }

    public boolean rename(String sessionId, String userId, String title) {
        return jdbcTemplate.update("""
                UPDATE chat_session SET title = ? WHERE session_id = ? AND user_id = ? AND status = 'ACTIVE'
                """, title, sessionId, userId) == 1;
    }

    public boolean softDelete(String sessionId, String userId) {
        return jdbcTemplate.update("""
                UPDATE chat_session SET status = 'DELETED' WHERE session_id = ? AND user_id = ? AND status = 'ACTIVE'
                """, sessionId, userId) == 1;
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM chat_session");
    }

    private SessionRecord map(ResultSet rs) throws SQLException {
        return new SessionRecord(
                rs.getString("session_id"),
                rs.getString("user_id"),
                rs.getString("title"),
                rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
