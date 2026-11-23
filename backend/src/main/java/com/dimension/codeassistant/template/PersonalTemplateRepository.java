package com.dimension.codeassistant.template;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 个人模板仓储：参数与变量声明以 JSON 落库，读取时还原为强类型列表。
 */
@Repository
public class PersonalTemplateRepository {

    private static final TypeReference<List<TemplateParamSchema>> PARAMS_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<VariableDeclaration>> VARIABLES_TYPE = new TypeReference<>() {
    };

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public PersonalTemplateRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public void insert(PersonalTemplate template) {
        jdbcTemplate.update("""
                INSERT INTO personal_template
                    (id, owner_user_id, name, description, target_file, body,
                     params_json, declared_variables_json, visibility, version, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE')
                """, template.id(), template.ownerUserId(), template.name(), template.description(),
                template.targetFile(), template.body(), writeJson(template.params()),
                writeJson(template.declaredVariables()), template.visibility(), template.version());
    }

    public Optional<PersonalTemplate> find(String id) {
        List<PersonalTemplate> rows = jdbcTemplate.query("""
                SELECT id, owner_user_id, name, description, target_file, body,
                       params_json, declared_variables_json, visibility, version, created_at, updated_at
                FROM personal_template WHERE id = ? AND status = 'ACTIVE'
                """, (rs, rowNum) -> map(rs), id);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public List<PersonalTemplate> listVisible(String userId) {
        return jdbcTemplate.query("""
                SELECT id, owner_user_id, name, description, target_file, body,
                       params_json, declared_variables_json, visibility, version, created_at, updated_at
                FROM personal_template
                WHERE status = 'ACTIVE' AND (owner_user_id = ? OR visibility = 'PUBLIC')
                ORDER BY updated_at DESC
                """, (rs, rowNum) -> map(rs), userId);
    }

    /**
     * 编辑并递增版本号；仅本人可改。
     */
    public boolean update(String id, String ownerUserId, String name, String description, String body,
                          String visibility) {
        return jdbcTemplate.update("""
                UPDATE personal_template
                SET name = ?, description = ?, body = ?, visibility = ?, version = version + 1
                WHERE id = ? AND owner_user_id = ? AND status = 'ACTIVE'
                """, name, description, body, visibility, id, ownerUserId) == 1;
    }

    public void deleteAll() {
        jdbcTemplate.update("DELETE FROM personal_template");
    }

    private PersonalTemplate map(ResultSet rs) throws SQLException {
        return new PersonalTemplate(
                rs.getString("id"),
                rs.getString("owner_user_id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getString("target_file"),
                rs.getString("body"),
                readJson(rs.getString("params_json"), PARAMS_TYPE),
                readJson(rs.getString("declared_variables_json"), VARIABLES_TYPE),
                rs.getString("visibility"),
                rs.getInt("version"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot serialize personal template", ex);
        }
    }

    private <T> T readJson(String json, TypeReference<T> type) {
        try {
            return objectMapper.readValue(json == null ? "[]" : json, type);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot parse personal template", ex);
        }
    }
}
