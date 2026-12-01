package com.dimension.codeassistant.memory.historical;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** {@link HistoricalEventJobRepository} 的 JdbcTemplate 实现（对齐 MemoryExtractionJobRepository 范式）。 */
@Repository
public class JdbcHistoricalEventJobRepository implements HistoricalEventJobRepository {

    private static final String COLUMNS =
            "job_id, task_id, user_id, session_id, status, attempt_count, next_retry_at, last_error, created_at, updated_at";

    private final JdbcTemplate jdbcTemplate;

    public JdbcHistoricalEventJobRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void insert(HistoricalEventJob job) {
        jdbcTemplate.update("""
                INSERT INTO historical_event_job
                    (job_id, task_id, user_id, session_id, status, attempt_count, next_retry_at, last_error)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, job.jobId(), job.taskId(), job.userId(), job.sessionId(), job.status(),
                job.attemptCount(), Timestamp.from(job.nextRetryAt()), job.lastError());
    }

    @Override
    public Optional<HistoricalEventJob> find(String jobId) {
        List<HistoricalEventJob> rows = jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM historical_event_job WHERE job_id = ?",
                (rs, rowNum) -> map(rs), jobId);
        return rows.stream().findFirst();
    }

    @Override
    @Transactional
    public Optional<HistoricalEventJob> claimNext(Instant now) {
        List<String> ids = jdbcTemplate.query("""
                SELECT job_id FROM historical_event_job
                WHERE status = 'PENDING' AND next_retry_at <= ?
                ORDER BY created_at, job_id LIMIT 1 FOR UPDATE
                """, (rs, rowNum) -> rs.getString("job_id"), Timestamp.from(now));
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        String jobId = ids.get(0);
        jdbcTemplate.update("""
                UPDATE historical_event_job SET status = 'RUNNING', attempt_count = attempt_count + 1
                WHERE job_id = ? AND status = 'PENDING'
                """, jobId);
        return find(jobId);
    }

    @Override
    public void markSucceeded(String jobId, int attemptCount) {
        jdbcTemplate.update("""
                UPDATE historical_event_job
                SET status = 'SUCCEEDED', last_error = NULL
                WHERE job_id = ? AND status = 'RUNNING' AND attempt_count = ?
                """, jobId, attemptCount);
    }

    @Override
    public void markFailed(String jobId, int attemptCount, String error) {
        jdbcTemplate.update("""
                UPDATE historical_event_job
                SET status = 'FAILED', last_error = ?
                WHERE job_id = ? AND status = 'RUNNING' AND attempt_count = ?
                """, error, jobId, attemptCount);
    }

    @Override
    public void markRetry(String jobId, int attemptCount, String error, Instant nextRetryAt) {
        jdbcTemplate.update("""
                UPDATE historical_event_job
                SET status = 'PENDING', next_retry_at = ?, last_error = ?
                WHERE job_id = ? AND status = 'RUNNING' AND attempt_count = ?
                """, Timestamp.from(nextRetryAt), error, jobId, attemptCount);
    }

    @Override
    public int recoverStale(Instant cutoff) {
        return jdbcTemplate.update("""
                UPDATE historical_event_job
                SET status = 'PENDING', next_retry_at = CURRENT_TIMESTAMP(6)
                WHERE status = 'RUNNING' AND updated_at < ?
                """, Timestamp.from(cutoff));
    }

    @Override
    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM historical_event_job");
    }

    private HistoricalEventJob map(ResultSet rs) throws SQLException {
        Timestamp nextRetryAt = rs.getTimestamp("next_retry_at");
        return new HistoricalEventJob(
                rs.getString("job_id"),
                rs.getString("task_id"),
                rs.getString("user_id"),
                rs.getString("session_id"),
                rs.getString("status"),
                rs.getInt("attempt_count"),
                nextRetryAt == null ? null : nextRetryAt.toInstant(),
                rs.getString("last_error"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
