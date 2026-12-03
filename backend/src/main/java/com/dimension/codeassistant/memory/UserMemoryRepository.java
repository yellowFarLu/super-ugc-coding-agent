package com.dimension.codeassistant.memory;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class UserMemoryRepository {

    private static final String COLUMNS = """
            memory_id, user_id, category, name, content, source, source_session_id, created_at, updated_at
            """;

    private final JdbcTemplate jdbcTemplate;

    public UserMemoryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(UserMemory memory) {
        jdbcTemplate.update("""
                INSERT INTO user_memory
                    (memory_id, user_id, category, name, content, source, source_session_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, memory.memoryId(), memory.userId(), memory.category().name(), memory.name(),
                memory.content(), memory.source().name(), memory.sourceSessionId());
    }

    public boolean updateManual(String memoryId, String userId, MemoryCategory category,
                                String name, String content) {
        return jdbcTemplate.update("""
                UPDATE user_memory
                SET category = ?, name = ?, content = ?, source = 'MANUAL'
                WHERE memory_id = ? AND user_id = ?
                """, category.name(), name, content, memoryId, userId) == 1;
    }

    @Transactional
    public boolean upsertAutomatic(String userId, MemoryCategory category, String name,
                                   String content, String sourceSessionId) {
        List<UserMemory> existing = jdbcTemplate.query("""
                SELECT memory_id, user_id, category, name, content, source, source_session_id, created_at, updated_at
                FROM user_memory WHERE user_id = ? AND category = ? AND name = ? FOR UPDATE
                """, (rs, rowNum) -> map(rs), userId, category.name(), name);
        if (!existing.isEmpty()) {
            UserMemory memory = existing.get(0);
            if (memory.source() == MemorySource.MANUAL) {
                return false;
            }
            jdbcTemplate.update("""
                    UPDATE user_memory SET content = ?, source_session_id = ?, updated_at = CURRENT_TIMESTAMP(6)
                    WHERE memory_id = ? AND user_id = ? AND source = 'AUTO'
                    """, content, sourceSessionId, memory.memoryId(), userId);
            return true;
        }
        insert(new UserMemory(UUID.randomUUID().toString(), userId, category, name, content,
                MemorySource.AUTO, sourceSessionId, null, null));
        return true;
    }

    public Optional<UserMemory> findOwned(String memoryId, String userId) {
        List<UserMemory> rows = jdbcTemplate.query("SELECT " + COLUMNS + """
                FROM user_memory WHERE memory_id = ? AND user_id = ?
                """, (rs, rowNum) -> map(rs), memoryId, userId);
        return rows.stream().findFirst();
    }

    public List<UserMemory> list(String userId, MemoryCategory category, String keyword) {
        StringBuilder sql = new StringBuilder("SELECT ").append(COLUMNS)
                .append("FROM user_memory WHERE user_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(userId);
        if (category != null) {
            sql.append(" AND category = ?");
            params.add(category.name());
        }
        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (name LIKE ? OR content LIKE ?)");
            String pattern = "%" + keyword.trim() + "%";
            params.add(pattern);
            params.add(pattern);
        }
        sql.append(" ORDER BY updated_at DESC, memory_id");
        return jdbcTemplate.query(sql.toString(), (rs, rowNum) -> map(rs), params.toArray());
    }

    public List<UserMemory> listForPrompt(String userId, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        return jdbcTemplate.query("SELECT " + COLUMNS + """
                FROM user_memory WHERE user_id = ?
                ORDER BY CASE source WHEN 'MANUAL' THEN 0 ELSE 1 END, updated_at DESC, memory_id
                LIMIT ?
                """, (rs, rowNum) -> map(rs), userId, limit);
    }

    public boolean deleteOwned(String memoryId, String userId) {
        return jdbcTemplate.update(
                "DELETE FROM user_memory WHERE memory_id = ? AND user_id = ?", memoryId, userId) == 1;
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM user_memory");
    }

    private UserMemory map(ResultSet rs) throws SQLException {
        return new UserMemory(
                rs.getString("memory_id"),
                rs.getString("user_id"),
                MemoryCategory.valueOf(rs.getString("category")),
                rs.getString("name"),
                rs.getString("content"),
                MemorySource.valueOf(rs.getString("source")),
                rs.getString("source_session_id"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
