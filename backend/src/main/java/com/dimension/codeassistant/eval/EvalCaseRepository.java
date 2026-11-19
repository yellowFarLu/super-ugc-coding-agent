package com.dimension.codeassistant.eval;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class EvalCaseRepository {

    private final JdbcTemplate jdbcTemplate;

    public EvalCaseRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * @return true 新写入；false 已存在（按 input_hash 去重）
     */
    public boolean saveIfAbsent(String caseId, String inputHash, EvalCase evalCase, String goldenDocsJson) {
        int rows = jdbcTemplate.update("""
                        INSERT IGNORE INTO eval_case
                            (case_id, input_text, input_hash, expected_text, golden_docs, category)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """,
                caseId, evalCase.input(), inputHash, evalCase.expected(), goldenDocsJson, evalCase.category());
        return rows == 1;
    }

    public long count() {
        Long value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM eval_case", Long.class);
        return value == null ? 0L : value;
    }

    public long countByCategory(String category) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM eval_case WHERE category = ?", Long.class, category);
        return value == null ? 0L : value;
    }

    public List<String> listInputs() {
        return jdbcTemplate.queryForList("SELECT input_text FROM eval_case ORDER BY created_at", String.class);
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM eval_case");
    }
}
