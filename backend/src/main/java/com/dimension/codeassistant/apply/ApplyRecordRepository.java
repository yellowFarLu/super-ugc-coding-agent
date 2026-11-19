package com.dimension.codeassistant.apply;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 应用记录：每次写链路尝试留痕（成功或写后失败）。
 */
@Repository
public class ApplyRecordRepository {

    private final JdbcTemplate jdbcTemplate;

    public ApplyRecordRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public String insert(String userId, String sessionId, String turnId, String projectId, String targetFile,
                         String status, String conflictJson, String snapshotId) {
        String id = UUID.randomUUID().toString();
        jdbcTemplate.update("""
                        INSERT INTO apply_record
                            (apply_record_id, user_id, session_id, turn_id, project_id, target_file,
                             status, conflict_json, snapshot_id)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                id, userId, sessionId, turnId, projectId, targetFile, status, conflictJson, snapshotId);
        return id;
    }

    public long count() {
        Long value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM apply_record", Long.class);
        return value == null ? 0L : value;
    }

    public String statusOf(String applyRecordId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM apply_record WHERE apply_record_id = ?", String.class, applyRecordId);
    }

    public String latestStatus() {
        var statuses = jdbcTemplate.queryForList(
                "SELECT status FROM apply_record ORDER BY created_at DESC, apply_record_id DESC LIMIT 1", String.class);
        return statuses.isEmpty() ? null : statuses.get(0);
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM apply_record");
    }
}
