package com.dimension.codeassistant.session;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MessageRepository {

    private final JdbcTemplate jdbcTemplate;

    public MessageRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void append(String messageId, String sessionId, String role, String content, String image) {
        jdbcTemplate.update("""
                INSERT INTO session_message (message_id, session_id, role, content, image_data)
                VALUES (?, ?, ?, ?, ?)
                """, messageId, sessionId, role, content, image);
    }

    public List<SessionMessage> listBySession(String sessionId) {
        return jdbcTemplate.query("""
                SELECT message_id, session_id, role, content, image_data, created_at
                FROM session_message WHERE session_id = ?
                ORDER BY created_at, message_id
                """, (rs, rowNum) -> map(rs), sessionId);
    }

    /**
     * 最近 N 条消息，按时间正序返回（用于 fork 继承上下文）。
     */
    public List<SessionMessage> recent(String sessionId, int limit) {
        List<SessionMessage> reversed = jdbcTemplate.query("""
                SELECT message_id, session_id, role, content, image_data, created_at
                FROM session_message WHERE session_id = ?
                ORDER BY created_at DESC, message_id DESC
                LIMIT ?
                """, (rs, rowNum) -> map(rs), sessionId, limit);
        Collections.reverse(reversed);
        return reversed;
    }

    /**
     * 只搜索用户自己的、未删除会话中的消息。
     */
    public List<SessionMessage> search(String userId, String keyword) {
        return jdbcTemplate.query("""
                SELECT m.message_id, m.session_id, m.role, m.content, m.image_data, m.created_at
                FROM session_message m
                JOIN chat_session s ON s.session_id = m.session_id
                WHERE s.user_id = ? AND s.status = 'ACTIVE' AND m.content LIKE ?
                ORDER BY m.created_at DESC, m.message_id DESC
                """, (rs, rowNum) -> map(rs), userId, "%" + keyword + "%");
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM session_message");
    }

    private SessionMessage map(ResultSet rs) throws SQLException {
        return new SessionMessage(
                rs.getString("message_id"),
                rs.getString("session_id"),
                rs.getString("role"),
                rs.getString("content"),
                rs.getString("image_data"),
                rs.getTimestamp("created_at").toInstant());
    }
}
