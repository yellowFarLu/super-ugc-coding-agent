package com.dimension.codeassistant.memory;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class UserMemorySettingsRepository {

    private final JdbcTemplate jdbcTemplate;

    public UserMemorySettingsRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean isAutoEnabled(String userId) {
        List<Boolean> rows = jdbcTemplate.query(
                "SELECT auto_enabled FROM user_memory_settings WHERE user_id = ?",
                (rs, rowNum) -> rs.getBoolean("auto_enabled"), userId);
        return rows.isEmpty() || rows.get(0);
    }

    public void setAutoEnabled(String userId, boolean enabled) {
        jdbcTemplate.update("""
                INSERT INTO user_memory_settings (user_id, auto_enabled) VALUES (?, ?)
                ON DUPLICATE KEY UPDATE auto_enabled = VALUES(auto_enabled)
                """, userId, enabled);
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM user_memory_settings");
    }
}
