package com.dimension.codeassistant.memory.historical;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 历史事件元数据的 JdbcTemplate 实现，对应 Flyway V18 的 historical_event 表。
 */
@Repository
public class JdbcHistoricalEventRepository implements HistoricalEventRepository {

    private static final String COLUMNS = """
            event_id, user_id, session_id, task_id, intent, summary, event_type,
            milvus_id, embedding_model, is_active, created_at, updated_at
            """;

    private final JdbcTemplate jdbcTemplate;

    public JdbcHistoricalEventRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void insert(HistoricalEvent event) {
        jdbcTemplate.update("""
                INSERT INTO historical_event
                    (event_id, user_id, session_id, task_id, intent, summary, event_type,
                     milvus_id, embedding_model, is_active)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    user_id = VALUES(user_id), session_id = VALUES(session_id),
                    task_id = VALUES(task_id), intent = VALUES(intent),
                    summary = VALUES(summary), event_type = VALUES(event_type),
                    milvus_id = VALUES(milvus_id), embedding_model = VALUES(embedding_model),
                    is_active = VALUES(is_active)
                """, event.eventId(), event.userId(), event.sessionId(), event.taskId(),
                event.intent(), event.summary(), event.eventType(), event.milvusId(),
                event.embeddingModel(), event.active());
    }

    @Override
    public List<HistoricalEvent> findByEventIds(List<String> eventIds) {
        if (eventIds == null || eventIds.isEmpty()) {
            return Collections.emptyList();
        }
        String placeholders = String.join(",", Collections.nCopies(eventIds.size(), "?"));
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + "FROM historical_event WHERE event_id IN (" + placeholders + ")",
                (rs, rowNum) -> mapRow(rs), eventIds.toArray());
    }

    @Override
    public Optional<HistoricalEvent> findByEventId(String eventId) {
        List<HistoricalEvent> rows = jdbcTemplate.query(
                "SELECT " + COLUMNS + "FROM historical_event WHERE event_id = ?",
                (rs, rowNum) -> mapRow(rs), eventId);
        return rows.stream().findFirst();
    }

    @Override
    public void deactivate(String eventId) {
        jdbcTemplate.update(
                "UPDATE historical_event SET is_active = 0, updated_at = CURRENT_TIMESTAMP(6) WHERE event_id = ?",
                eventId);
    }

    private HistoricalEvent mapRow(ResultSet rs) throws SQLException {
        return new HistoricalEvent(
                rs.getString("event_id"),
                rs.getString("user_id"),
                rs.getString("session_id"),
                rs.getString("task_id"),
                rs.getString("intent"),
                rs.getString("summary"),
                rs.getString("event_type"),
                (Long) rs.getObject("milvus_id"),
                rs.getString("embedding_model"),
                rs.getBoolean("is_active"),
                toInstant(rs.getTimestamp("created_at")),
                toInstant(rs.getTimestamp("updated_at")));
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
