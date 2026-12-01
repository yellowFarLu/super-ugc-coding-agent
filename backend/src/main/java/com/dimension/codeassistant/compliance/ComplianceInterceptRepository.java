package com.dimension.codeassistant.compliance;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ComplianceInterceptRepository {

    private final JdbcTemplate jdbcTemplate;

    public ComplianceInterceptRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void save(String direction, SafetyDecision decision, String rule,
                     String sessionId, String userId, String content) {
        jdbcTemplate.update("""
                INSERT INTO compliance_intercept (id, direction, action, rule, digest, session_id, user_id, content)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID().toString().replace("-", ""), direction,
                decision.action().name(), rule, decision.digest(), sessionId, userId, content);
    }

    public List<ComplianceIntercept> listByDirection(String direction) {
        return jdbcTemplate.query("""
                SELECT id, direction, action, rule, digest, session_id, user_id, content, created_at
                FROM compliance_intercept WHERE direction = ?
                ORDER BY created_at DESC
                """, (rs, rowNum) -> new ComplianceIntercept(
                rs.getString("id"),
                rs.getString("direction"),
                rs.getString("action"),
                rs.getString("rule"),
                rs.getString("digest"),
                rs.getString("session_id"),
                rs.getString("user_id"),
                rs.getString("content"),
                rs.getTimestamp("created_at").toInstant()), direction);
    }

    /**
     * 管理端查询：direction 为空时返回全部方向，默认按时间倒序。
     */
    public List<ComplianceIntercept> list(String direction, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        if (direction == null || direction.isBlank()) {
            return jdbcTemplate.query("""
                    SELECT id, direction, action, rule, digest, session_id, user_id, content, created_at
                    FROM compliance_intercept
                    ORDER BY created_at DESC
                    LIMIT ?
                    """, (rs, rowNum) -> map(rs), safeLimit);
        }
        return jdbcTemplate.query("""
                SELECT id, direction, action, rule, digest, session_id, user_id, content, created_at
                FROM compliance_intercept WHERE direction = ?
                ORDER BY created_at DESC
                LIMIT ?
                """, (rs, rowNum) -> map(rs), direction.toUpperCase(), safeLimit);
    }

    public long count(String direction) {
        Long value;
        if (direction == null || direction.isBlank()) {
            value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM compliance_intercept", Long.class);
        } else {
            value = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM compliance_intercept WHERE direction = ?", Long.class,
                    direction.toUpperCase());
        }
        return value == null ? 0L : value;
    }

    private ComplianceIntercept map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ComplianceIntercept(
                rs.getString("id"),
                rs.getString("direction"),
                rs.getString("action"),
                rs.getString("rule"),
                rs.getString("digest"),
                rs.getString("session_id"),
                rs.getString("user_id"),
                rs.getString("content"),
                rs.getTimestamp("created_at").toInstant());
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM compliance_intercept");
    }
}
