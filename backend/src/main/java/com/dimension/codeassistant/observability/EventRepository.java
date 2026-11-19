package com.dimension.codeassistant.observability;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * trace_event 仓储。写入使用 INSERT IGNORE，依赖主键 event_id 实现幂等。
 */
@Repository
public class EventRepository {

    private final JdbcTemplate jdbcTemplate;

    public EventRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * @return true 表示新写入；false 表示 eventId 已存在（重复事件被忽略）
     */
    public boolean saveIfAbsent(TraceEvent event) {
        int rows = jdbcTemplate.update("""
                        INSERT IGNORE INTO trace_event
                            (event_id, trace_id, session_id, turn_id, stage, method,
                             input_digest, output_digest, duration_ms, result, error_code)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                event.eventId(), event.traceId(), event.sessionId(), event.turnId(),
                event.stage(), event.method(), event.inputDigest(), event.outputDigest(),
                event.durationMs(), event.result(), event.errorCode());
        return rows == 1;
    }

    public long count() {
        Long value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM trace_event", Long.class);
        return value == null ? 0L : value;
    }

    public List<TraceEvent> findAll() {
        return jdbcTemplate.query("""
                SELECT event_id, trace_id, session_id, turn_id, stage, method,
                       input_digest, output_digest, duration_ms, result, error_code
                FROM trace_event
                ORDER BY seq
                """, (rs, rowNum) -> map(rs));
    }

    public List<TraceEvent> findByTraceId(String traceId) {
        return jdbcTemplate.query("""
                SELECT event_id, trace_id, session_id, turn_id, stage, method,
                       input_digest, output_digest, duration_ms, result, error_code
                FROM trace_event
                WHERE trace_id = ?
                ORDER BY seq
                """, (rs, rowNum) -> map(rs), traceId);
    }

    public List<TraceEvent> findBySessionId(String sessionId) {
        return jdbcTemplate.query("""
                SELECT event_id, trace_id, session_id, turn_id, stage, method,
                       input_digest, output_digest, duration_ms, result, error_code
                FROM trace_event
                WHERE session_id = ?
                ORDER BY seq
                """, (rs, rowNum) -> map(rs), sessionId);
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM trace_event");
    }

    private TraceEvent map(ResultSet rs) throws SQLException {
        return new TraceEvent(
                rs.getString("event_id"),
                rs.getString("trace_id"),
                rs.getString("session_id"),
                rs.getString("turn_id"),
                rs.getString("stage"),
                rs.getString("method"),
                rs.getString("input_digest"),
                rs.getString("output_digest"),
                rs.getLong("duration_ms"),
                rs.getString("result"),
                rs.getString("error_code"));
    }
}
