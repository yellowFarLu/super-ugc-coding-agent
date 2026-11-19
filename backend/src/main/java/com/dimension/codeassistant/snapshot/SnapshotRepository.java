package com.dimension.codeassistant.snapshot;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class SnapshotRepository {

    private final JdbcTemplate jdbcTemplate;

    public SnapshotRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public long currentVersion(String projectId) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(version), 0) FROM snapshot WHERE project_id = ?", Long.class, projectId);
        return value == null ? 0L : value;
    }

    public void insert(Snapshot snapshot) {
        try {
            jdbcTemplate.update("""
                            INSERT INTO snapshot
                                (snapshot_id, project_id, version, before_code, after_code, variables_json,
                                 assets_json, source_session_id, trace_id, reverted_from)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """,
                    snapshot.snapshotId(), snapshot.projectId(), snapshot.version(), snapshot.beforeCode(),
                    snapshot.afterCode(), snapshot.variablesJson(), snapshot.assetsJson(),
                    snapshot.sourceSessionId(), snapshot.traceId(), snapshot.revertedFrom());
        } catch (DuplicateKeyException ex) {
            throw new OptimisticLockException("snapshot version conflict for project " + snapshot.projectId());
        }
    }

    public Snapshot get(String snapshotId) {
        List<Snapshot> rows = jdbcTemplate.query("""
                SELECT snapshot_id, project_id, version, before_code, after_code, variables_json,
                       assets_json, source_session_id, trace_id, reverted_from, created_at
                FROM snapshot WHERE snapshot_id = ?
                """, (rs, rowNum) -> map(rs), snapshotId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("snapshot not found: " + snapshotId);
        }
        return rows.get(0);
    }

    public List<Snapshot> list(String projectId) {
        return jdbcTemplate.query("""
                SELECT snapshot_id, project_id, version, before_code, after_code, variables_json,
                       assets_json, source_session_id, trace_id, reverted_from, created_at
                FROM snapshot WHERE project_id = ? ORDER BY version
                """, (rs, rowNum) -> map(rs), projectId);
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM snapshot");
    }

    private Snapshot map(ResultSet rs) throws SQLException {
        return new Snapshot(
                rs.getString("snapshot_id"),
                rs.getString("project_id"),
                rs.getLong("version"),
                rs.getString("before_code"),
                rs.getString("after_code"),
                rs.getString("variables_json"),
                rs.getString("assets_json"),
                rs.getString("source_session_id"),
                rs.getString("trace_id"),
                rs.getString("reverted_from"),
                rs.getTimestamp("created_at").toInstant());
    }
}
