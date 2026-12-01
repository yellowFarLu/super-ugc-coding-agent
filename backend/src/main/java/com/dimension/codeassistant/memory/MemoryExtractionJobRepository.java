package com.dimension.codeassistant.memory;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class MemoryExtractionJobRepository {

    private static final String COLUMNS = """
            job_id, user_id, session_id, turn_id, user_message, assistant_message, status,
            attempt_count, next_retry_at, last_error, created_at, updated_at
            """;

    private final JdbcTemplate jdbcTemplate;

    public MemoryExtractionJobRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(MemoryExtractionJob job) {
        jdbcTemplate.update("""
                INSERT INTO memory_extraction_job
                    (job_id, user_id, session_id, turn_id, user_message, assistant_message,
                     status, attempt_count, next_retry_at, last_error)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, job.jobId(), job.userId(), job.sessionId(), job.turnId(), job.userMessage(),
                job.assistantMessage(), job.status(), job.attemptCount(),
                Timestamp.from(job.nextRetryAt()), job.lastError());
    }

    public Optional<MemoryExtractionJob> find(String jobId) {
        List<MemoryExtractionJob> rows = jdbcTemplate.query("SELECT " + COLUMNS + """
                FROM memory_extraction_job WHERE job_id = ?
                """, (rs, rowNum) -> map(rs), jobId);
        return rows.stream().findFirst();
    }

    @Transactional
    public Optional<MemoryExtractionJob> claimNext(Instant now) {
        List<String> ids = jdbcTemplate.query("""
                SELECT job_id FROM memory_extraction_job
                WHERE status = 'PENDING' AND next_retry_at <= ?
                ORDER BY created_at, job_id LIMIT 1 FOR UPDATE
                """, (rs, rowNum) -> rs.getString("job_id"), Timestamp.from(now));
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        String jobId = ids.get(0);
        jdbcTemplate.update("""
                UPDATE memory_extraction_job SET status = 'RUNNING', attempt_count = attempt_count + 1
                WHERE job_id = ? AND status = 'PENDING'
                """, jobId);
        return find(jobId);
    }

    public void markRetry(String jobId, int attemptCount, String error, Instant nextRetryAt) {
        jdbcTemplate.update("""
                UPDATE memory_extraction_job
                SET status = 'PENDING', next_retry_at = ?, last_error = ?
                WHERE job_id = ? AND status = 'RUNNING' AND attempt_count = ?
                """, Timestamp.from(nextRetryAt), error, jobId, attemptCount);
    }

    public void markSucceeded(String jobId, int attemptCount) {
        jdbcTemplate.update("""
                UPDATE memory_extraction_job
                SET status = 'SUCCEEDED', user_message = NULL, assistant_message = NULL, last_error = NULL
                WHERE job_id = ? AND status = 'RUNNING' AND attempt_count = ?
                """, jobId, attemptCount);
    }

    public void markFailed(String jobId, int attemptCount, String error) {
        jdbcTemplate.update("""
                UPDATE memory_extraction_job
                SET status = 'FAILED', user_message = NULL, assistant_message = NULL, last_error = ?
                WHERE job_id = ? AND status = 'RUNNING' AND attempt_count = ?
                """, error, jobId, attemptCount);
    }

    public int heartbeat(String jobId, int attemptCount) {
        return jdbcTemplate.update("""
                UPDATE memory_extraction_job SET updated_at = CURRENT_TIMESTAMP(6)
                WHERE job_id = ? AND status = 'RUNNING' AND attempt_count = ?
                """, jobId, attemptCount);
    }

    public int recoverStale(Instant cutoff) {
        return jdbcTemplate.update("""
                UPDATE memory_extraction_job
                SET status = 'PENDING', next_retry_at = CURRENT_TIMESTAMP(6)
                WHERE status = 'RUNNING' AND updated_at < ?
                """, Timestamp.from(cutoff));
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM memory_extraction_job");
    }

    private MemoryExtractionJob map(ResultSet rs) throws SQLException {
        Timestamp nextRetryAt = rs.getTimestamp("next_retry_at");
        return new MemoryExtractionJob(
                rs.getString("job_id"),
                rs.getString("user_id"),
                rs.getString("session_id"),
                rs.getString("turn_id"),
                rs.getString("user_message"),
                rs.getString("assistant_message"),
                rs.getString("status"),
                rs.getInt("attempt_count"),
                nextRetryAt == null ? null : nextRetryAt.toInstant(),
                rs.getString("last_error"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
