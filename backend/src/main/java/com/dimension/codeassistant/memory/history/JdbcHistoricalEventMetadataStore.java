package com.dimension.codeassistant.memory.history;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcHistoricalEventMetadataStore {

    private static final String COLUMNS = """
            event_id, parent_id, user_id, session_id, task_id, project_id, intent, goal, decisions,
            execution_summary, outcome, reflection, version, sources_json, is_active, index_status, created_at
            """;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public JdbcHistoricalEventMetadataStore(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public void saveParentWithChildren(HistoricalEvent parent, List<HistoricalEvent> children) {
        validateExistingFamilyIds(parent, children);
        upsertParent(parent);
        for (HistoricalEvent child : children) {
            upsertChild(child);
        }
    }

    public void markIndexStatus(String eventId, String indexStatus) {
        jdbcTemplate.update("""
                UPDATE historical_event SET index_status = ? WHERE event_id = ? OR parent_id = ?
                """, indexStatus, eventId, eventId);
    }

    public List<HistoricalEvent> findActiveParents(List<String> parentIds, HistoricalEventQuery query) {
        if (parentIds.isEmpty()) {
            return List.of();
        }
        List<Object> parameters = new ArrayList<>(parentIds);
        parameters.add(query.userId());
        StringBuilder sql = new StringBuilder("SELECT ").append(COLUMNS).append("""
                 FROM historical_event
                 WHERE parent_id IS NULL AND event_id IN (
                """);
        sql.append(String.join(", ", Collections.nCopies(parentIds.size(), "?")));
        sql.append(") AND user_id = ? AND is_active = TRUE AND index_status = 'INDEXED'");
        if (!query.crossProject()) {
            sql.append(" AND project_id = ?");
            parameters.add(query.projectId());
        }
        if (!query.crossSession()) {
            sql.append(" AND session_id = ?");
            parameters.add(query.sessionId());
        }
        List<HistoricalEvent> rows = jdbcTemplate.query(
                sql.toString(), (rs, rowNum) -> mapEvent(rs), parameters.toArray());
        Map<String, HistoricalEvent> byId = new HashMap<>();
        for (HistoricalEvent row : rows) {
            byId.put(row.eventId(), row);
        }
        List<HistoricalEvent> ordered = new ArrayList<>();
        for (String parentId : parentIds) {
            HistoricalEvent event = byId.get(parentId);
            if (event != null) {
                ordered.add(event);
                if (ordered.size() == query.limit()) {
                    break;
                }
            }
        }
        return ordered;
    }

    @Transactional
    public HistoricalEvent deactivate(String eventId, String userId) {
        List<HistoricalEvent> rows = jdbcTemplate.query("SELECT " + COLUMNS + """
                 FROM historical_event WHERE event_id = ? AND parent_id IS NULL AND user_id = ?
                """, (rs, rowNum) -> mapEvent(rs), eventId, userId);
        if (rows.isEmpty()) {
            return null;
        }
        HistoricalEvent parent = rows.get(0);
        if (!parent.active() && "DEACTIVATED".equals(parent.indexStatus())) {
            return parent;
        }
        jdbcTemplate.update("""
                UPDATE historical_event SET is_active = FALSE, index_status = 'DEACTIVATION_PENDING'
                WHERE (event_id = ? OR parent_id = ?) AND user_id = ?
                """, eventId, eventId, userId);
        return parent;
    }

    private void validateExistingFamilyIds(HistoricalEvent parent, List<HistoricalEvent> children) {
        List<String> eventIds = new ArrayList<>();
        eventIds.add(parent.eventId());
        eventIds.addAll(children.stream().map(HistoricalEvent::eventId).toList());
        String placeholders = String.join(", ", Collections.nCopies(eventIds.size(), "?"));
        List<HistoricalEvent> existing = jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM historical_event WHERE event_id IN (" + placeholders + ")",
                (rs, rowNum) -> mapEvent(rs), eventIds.toArray());
        Map<String, HistoricalEvent> byId = new HashMap<>();
        for (HistoricalEvent event : existing) {
            byId.put(event.eventId(), event);
        }
        HistoricalEvent existingParent = byId.get(parent.eventId());
        if (existingParent != null && (existingParent.parentId() != null || !sameIdentity(parent, existingParent))) {
            throw new IllegalArgumentException("parent eventId conflicts with an existing family");
        }
        for (HistoricalEvent child : children) {
            HistoricalEvent existingChild = byId.get(child.eventId());
            if (existingChild != null && (!parent.eventId().equals(existingChild.parentId())
                    || !sameIdentity(child, existingChild))) {
                throw new IllegalArgumentException("child eventId conflicts with an existing family");
            }
        }
    }

    private boolean sameIdentity(HistoricalEvent requested, HistoricalEvent existing) {
        return Objects.equals(requested.userId(), existing.userId())
                && Objects.equals(requested.projectId(), existing.projectId())
                && Objects.equals(requested.sessionId(), existing.sessionId())
                && Objects.equals(requested.taskId(), existing.taskId());
    }

    private void upsertParent(HistoricalEvent event) {
        jdbcTemplate.update("""
                INSERT INTO historical_event
                    (event_id, parent_id, user_id, session_id, task_id, project_id, intent, goal, decisions,
                     execution_summary, outcome, reflection, version, sources_json, is_active, index_status, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    parent_id = VALUES(parent_id), user_id = VALUES(user_id), session_id = VALUES(session_id),
                    task_id = VALUES(task_id), project_id = VALUES(project_id), intent = VALUES(intent),
                    goal = VALUES(goal), decisions = VALUES(decisions), execution_summary = VALUES(execution_summary),
                    outcome = VALUES(outcome), reflection = VALUES(reflection), version = VALUES(version),
                    sources_json = VALUES(sources_json), is_active = VALUES(is_active),
                    index_status = VALUES(index_status)
                """, event.eventId(), event.parentId(), event.userId(), event.sessionId(), event.taskId(),
                event.projectId(), event.intent(), event.goal(), event.decisions(), event.executionSummary(),
                event.outcome(), event.reflection(), event.version(), writeJson(event.sources()), event.active(),
                event.indexStatus(), Timestamp.from(event.createdAt()));
    }

    private void upsertChild(HistoricalEvent event) {
        jdbcTemplate.update("""
                INSERT INTO historical_event
                    (event_id, parent_id, user_id, session_id, task_id, project_id, intent, goal, decisions,
                     execution_summary, outcome, reflection, version, sources_json, is_active, index_status, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, NULL, NULL, ?, NULL, NULL, ?, '[]', ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    parent_id = VALUES(parent_id), user_id = VALUES(user_id), session_id = VALUES(session_id),
                    task_id = VALUES(task_id), project_id = VALUES(project_id), intent = VALUES(intent),
                    goal = NULL, decisions = NULL, execution_summary = VALUES(execution_summary),
                    outcome = NULL, reflection = NULL, version = VALUES(version), sources_json = '[]',
                    is_active = VALUES(is_active), index_status = VALUES(index_status)
                """, event.eventId(), event.parentId(), event.userId(), event.sessionId(), event.taskId(),
                event.projectId(), event.intent(), event.executionSummary(), event.version(), event.active(),
                event.indexStatus(), Timestamp.from(event.createdAt()));
    }

    private HistoricalEvent mapEvent(ResultSet rs) throws SQLException {
        return new HistoricalEvent(
                rs.getString("event_id"), rs.getString("parent_id"), rs.getString("user_id"),
                rs.getString("session_id"), rs.getString("task_id"), rs.getString("project_id"),
                rs.getString("intent"), rs.getString("goal"), rs.getString("decisions"),
                rs.getString("execution_summary"), rs.getString("outcome"), rs.getString("reflection"),
                rs.getLong("version"), readJson(rs.getString("sources_json")), rs.getBoolean("is_active"),
                rs.getString("index_status"), rs.getTimestamp("created_at").toInstant());
    }

    private String writeJson(JsonNode value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot serialize historical event sources", ex);
        }
    }

    private JsonNode readJson(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot parse historical event sources", ex);
        }
    }
}
