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

    public void save(String direction, SafetyDecision decision, String rule) {
        jdbcTemplate.update("""
                INSERT INTO compliance_intercept (id, direction, action, rule, digest)
                VALUES (?, ?, ?, ?, ?)
                """, UUID.randomUUID().toString().replace("-", ""), direction,
                decision.action().name(), rule, decision.digest());
    }

    public List<ComplianceIntercept> listByDirection(String direction) {
        return jdbcTemplate.query("""
                SELECT id, direction, action, rule, digest, created_at
                FROM compliance_intercept WHERE direction = ?
                ORDER BY created_at DESC
                """, (rs, rowNum) -> new ComplianceIntercept(
                rs.getString("id"),
                rs.getString("direction"),
                rs.getString("action"),
                rs.getString("rule"),
                rs.getString("digest"),
                rs.getTimestamp("created_at").toInstant()), direction);
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM compliance_intercept");
    }
}
