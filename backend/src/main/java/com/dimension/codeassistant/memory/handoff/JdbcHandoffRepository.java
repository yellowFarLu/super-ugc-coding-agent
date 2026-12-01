package com.dimension.codeassistant.memory.handoff;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 交接清单的 JdbcTemplate 实现，对应 Flyway V17 的 4 张表。
 */
@Repository
public class JdbcHandoffRepository implements HandoffRepository {

    private static final String HANDOFF_COLUMNS = """
            task_id, user_id, session_id, status, original_requirement,
            current_goal, confirmed_doc_version, waiting_action, open_questions,
            version, created_at, updated_at
            """;

    private final JdbcTemplate jdbcTemplate;

    public JdbcHandoffRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Optional<Handoff> findByTaskId(String taskId) {
        List<Handoff> rows = jdbcTemplate.query(
                "SELECT " + HANDOFF_COLUMNS + "FROM handoff WHERE task_id = ?",
                (rs, rowNum) -> mapHandoff(rs), taskId);
        return rows.stream().findFirst();
    }

    @Override
    public List<HandoffExecutedNode> listExecutedNodes(String taskId) {
        return jdbcTemplate.query("""
                SELECT task_id, step_index, node_type, node_summary, created_at
                FROM handoff_executed_node WHERE task_id = ? ORDER BY step_index
                """, (rs, rowNum) -> new HandoffExecutedNode(
                        rs.getString("task_id"), rs.getInt("step_index"),
                        rs.getString("node_type"), rs.getString("node_summary"),
                        toInstant(rs.getTimestamp("created_at"))), taskId);
    }

    @Override
    public List<HandoffDataReference> listDataReferences(String taskId) {
        return jdbcTemplate.query("""
                SELECT ref_id, task_id, ref_type, ref_name, ref_value, created_at
                FROM handoff_data_reference WHERE task_id = ? ORDER BY ref_id
                """, (rs, rowNum) -> new HandoffDataReference(
                        rs.getLong("ref_id"), rs.getString("task_id"),
                        rs.getString("ref_type"), rs.getString("ref_name"),
                        rs.getString("ref_value"), toInstant(rs.getTimestamp("created_at"))), taskId);
    }

    @Override
    public List<HandoffAbandonedPath> listAbandonedPaths(String taskId) {
        return jdbcTemplate.query("""
                SELECT path_id, task_id, path_summary, reason, created_at
                FROM handoff_abandoned_path WHERE task_id = ? ORDER BY path_id
                """, (rs, rowNum) -> new HandoffAbandonedPath(
                        rs.getLong("path_id"), rs.getString("task_id"),
                        rs.getString("path_summary"), rs.getString("reason"),
                        toInstant(rs.getTimestamp("created_at"))), taskId);
    }

    @Override
    public void saveExecutedNode(HandoffExecutedNode node) {
        jdbcTemplate.update("""
                INSERT INTO handoff_executed_node (task_id, step_index, node_type, node_summary)
                VALUES (?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE node_type = VALUES(node_type), node_summary = VALUES(node_summary)
                """, node.taskId(), node.stepIndex(), node.nodeType(), node.nodeSummary());
    }

    @Override
    public Optional<Handoff> findLatestResumableBySession(String sessionId) {
        List<Handoff> rows = jdbcTemplate.query(
                "SELECT " + HANDOFF_COLUMNS + """
                FROM handoff
                WHERE session_id = ? AND status NOT IN ('COMPLETED', 'FAILED', 'CANCELLED')
                ORDER BY updated_at DESC, task_id DESC
                LIMIT 1
                """, (rs, rowNum) -> mapHandoff(rs), sessionId);
        return rows.stream().findFirst();
    }

    private Handoff mapHandoff(ResultSet rs) throws SQLException {
        return new Handoff(
                rs.getString("task_id"),
                rs.getString("user_id"),
                rs.getString("session_id"),
                rs.getString("status"),
                rs.getString("original_requirement"),
                rs.getString("current_goal"),
                rs.getString("confirmed_doc_version"),
                rs.getString("waiting_action"),
                rs.getString("open_questions"),
                rs.getInt("version"),
                toInstant(rs.getTimestamp("created_at")),
                toInstant(rs.getTimestamp("updated_at")));
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
