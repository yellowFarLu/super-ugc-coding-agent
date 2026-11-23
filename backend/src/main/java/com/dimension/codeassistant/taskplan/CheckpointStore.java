package com.dimension.codeassistant.taskplan;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Checkpoint 仓储：saveStepIfAbsent 依赖主键实现幂等，恢复时已完成步骤不会被重复执行。
 */
@Repository
public class CheckpointStore {

    private final JdbcTemplate jdbcTemplate;

    public CheckpointStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * @return true 表示首次写入；false 表示该步骤已存在（幂等跳过）
     */
    public boolean saveStepIfAbsent(String taskId, int stepIndex, TaskState state, String payloadJson) {
        int rows = jdbcTemplate.update("""
                INSERT IGNORE INTO task_checkpoint (task_id, step_index, state, payload_json)
                VALUES (?, ?, ?, ?)
                """, taskId, stepIndex, state.name(), payloadJson);
        return rows == 1;
    }

    public void save(String taskId, int stepIndex, TaskState state, String payloadJson) {
        jdbcTemplate.update("""
                INSERT INTO task_checkpoint (task_id, step_index, state, payload_json)
                VALUES (?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE state = VALUES(state), payload_json = VALUES(payload_json)
                """, taskId, stepIndex, state.name(), payloadJson);
    }

    public Optional<TaskCheckpoint> resume(String taskId) {
        List<TaskCheckpoint> rows = jdbcTemplate.query("""
                SELECT task_id, step_index, state, payload_json, updated_at
                FROM task_checkpoint WHERE task_id = ?
                ORDER BY step_index DESC
                LIMIT 1
                """, (rs, rowNum) -> map(rs), taskId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Set<Integer> completedSteps(String taskId) {
        return jdbcTemplate.queryForList(
                        "SELECT step_index FROM task_checkpoint WHERE task_id = ?", Integer.class, taskId)
                .stream()
                .collect(Collectors.toCollection(java.util.TreeSet::new));
    }

    public List<TaskCheckpoint> list(String taskId) {
        return jdbcTemplate.query("""
                SELECT task_id, step_index, state, payload_json, updated_at
                FROM task_checkpoint WHERE task_id = ?
                ORDER BY step_index
                """, (rs, rowNum) -> map(rs), taskId);
    }

    /**
     * 管理端任务总览：全部检查点按任务与步骤排序，供上层聚合任务进度。
     */
    public List<TaskCheckpoint> listAll() {
        return jdbcTemplate.query("""
                SELECT task_id, step_index, state, payload_json, updated_at
                FROM task_checkpoint
                ORDER BY task_id, step_index
                """, (rs, rowNum) -> map(rs));
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM task_checkpoint");
    }

    private TaskCheckpoint map(ResultSet rs) throws SQLException {
        return new TaskCheckpoint(
                rs.getString("task_id"),
                rs.getInt("step_index"),
                TaskState.valueOf(rs.getString("state")),
                rs.getString("payload_json"),
                rs.getTimestamp("updated_at").toInstant());
    }
}
