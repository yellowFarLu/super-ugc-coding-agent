package com.dimension.codeassistant.agent.task;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import com.dimension.codeassistant.taskplan.TaskEvent;
import com.dimension.codeassistant.taskplan.TaskState;
import com.dimension.codeassistant.taskplan.TaskStateMachine;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class JdbcAgentTaskStore implements AgentTaskStore {

    private static final int RECENT_EVENT_LIMIT = 20;
    private static final String TASK_COLUMNS = """
            task_id, session_id, user_id, source, state, wait_reason, current_step,
            current_document_version, active_session_id, created_at, updated_at, completed_at
            """;
    private static final String EVENT_COLUMNS = """
            event_id, task_id, step_id, document_version, trace_id, turn_id, type,
            duration_ms, status, error_code, metadata, created_at
            """;
    private static final String DOCUMENT_COLUMNS = """
            task_id, document_version, markdown, sources_json, assumptions_json,
            content_hash, confirmed_by, confirmed_at, created_at
            """;
    private static final TypeReference<List<DocumentSource>> SOURCES_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<String>> ASSUMPTIONS_TYPE = new TypeReference<>() {
    };

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public JdbcAgentTaskStore(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                              PlatformTransactionManager transactionManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Override
    public AgentTask create(String taskId, String sessionId, String userId, String source, String originalRequest) {
        return withSessionLock(sessionId, () -> {
            if (findActive(sessionId).isPresent()) {
                throw new IllegalStateException("active task already exists for session: " + sessionId);
            }
            jdbcTemplate.update("""
                    INSERT INTO agent_task
                        (task_id, session_id, user_id, source, original_request, state, current_step,
                         active_session_id)
                    VALUES (?, ?, ?, ?, ?, 'PENDING', 0, ?)
                    """, taskId, sessionId, userId, source, originalRequest, sessionId);
            return getOwned(taskId, sessionId);
        });
    }

    @Override
    public AgentTask getOwned(String taskId, String sessionId) {
        List<AgentTask> rows = jdbcTemplate.query("SELECT " + TASK_COLUMNS + """
                FROM agent_task WHERE task_id = ? AND session_id = ?
                """, (rs, rowNum) -> mapTask(rs), taskId, sessionId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public Optional<AgentTask> findActive(String sessionId) {
        List<AgentTask> rows = jdbcTemplate.query("SELECT " + TASK_COLUMNS + """
                FROM agent_task WHERE active_session_id = ?
                """, (rs, rowNum) -> mapTask(rs), sessionId);
        return rows.stream().findFirst();
    }

    @Override
    public <T> T withSessionLock(String sessionId, Supplier<T> action) {
        return transactionTemplate.execute(status -> {
            jdbcTemplate.update("INSERT IGNORE INTO agent_session_lock (session_id) VALUES (?)", sessionId);
            jdbcTemplate.queryForObject(
                    "SELECT session_id FROM agent_session_lock WHERE session_id = ? FOR UPDATE",
                    String.class, sessionId);
            return action.get();
        });
    }

    @Override
    public AgentTask transition(String taskId, TaskEvent event, WaitReason reason, int currentStep) {
        AgentTask existing = findTask(taskId).orElseThrow(() -> unknownTask(taskId));
        return withSessionLock(existing.sessionId(), () -> {
            AgentTask current = findTask(taskId).orElseThrow(() -> unknownTask(taskId));
            TaskState next = TaskStateMachine.transition(current.state(), event);
            if (next == TaskState.WAITING_CONFIRM && reason == null) {
                throw new IllegalArgumentException("WAITING_CONFIRM requires a wait reason");
            }
            WaitReason nextReason = next == TaskState.WAITING_CONFIRM ? reason : null;
            boolean terminal = TaskStateMachine.isTerminal(next);
            int rows = jdbcTemplate.update("""
                    UPDATE agent_task
                    SET state = ?, wait_reason = ?, current_step = ?, active_session_id = ?, completed_at = ?
                    WHERE task_id = ? AND state = ?
                    """, next.name(), nextReason == null ? null : nextReason.name(), currentStep,
                    terminal ? null : current.sessionId(), terminal ? Timestamp.from(Instant.now()) : null,
                    taskId, current.state().name());
            if (rows != 1) {
                throw new IllegalStateException("任务状态已被并发变更，禁止从 "
                        + current.state() + " 迁移为 " + next);
            }
            return findTask(taskId).orElseThrow(() -> unknownTask(taskId));
        });
    }

    @Override
    public void appendEvent(AgentTaskEvent event) {
        jdbcTemplate.update("""
                INSERT INTO agent_task_event
                    (event_id, task_id, step_id, document_version, trace_id, turn_id, type,
                     duration_ms, status, error_code, metadata, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, event.eventId(), event.taskId(), event.stepId(), event.documentVersion(),
                event.traceId(), event.turnId(), event.type(), event.durationMs(), event.status(),
                event.errorCode(), writeJson(event.metadata()), Timestamp.from(event.createdAt()));
    }

    @Override
    public List<AgentTaskEvent> events(String taskId) {
        return jdbcTemplate.query("SELECT " + EVENT_COLUMNS + """
                FROM agent_task_event WHERE task_id = ? ORDER BY seq
                """, (rs, rowNum) -> mapEvent(rs), taskId);
    }

    @Override
    public Optional<AgentTaskView> currentView(String sessionId) {
        Optional<AgentTask> task = findActive(sessionId);
        if (task.isEmpty()) {
            return Optional.empty();
        }
        AgentTask current = task.get();
        ProductDocument document = current.currentDocumentVersion() == null
                ? null
                : findDocument(current.taskId(), current.currentDocumentVersion()).orElse(null);
        return Optional.of(new AgentTaskView(current, document, recentEvents(current.taskId())));
    }

    private Optional<AgentTask> findTask(String taskId) {
        List<AgentTask> rows = jdbcTemplate.query("SELECT " + TASK_COLUMNS + """
                FROM agent_task WHERE task_id = ?
                """, (rs, rowNum) -> mapTask(rs), taskId);
        return rows.stream().findFirst();
    }

    private Optional<ProductDocument> findDocument(String taskId, int version) {
        List<ProductDocument> rows = jdbcTemplate.query("SELECT " + DOCUMENT_COLUMNS + """
                FROM agent_task_document WHERE task_id = ? AND document_version = ?
                """, (rs, rowNum) -> mapDocument(rs), taskId, version);
        return rows.stream().findFirst();
    }

    private List<AgentTaskEvent> recentEvents(String taskId) {
        List<AgentTaskEvent> rows = jdbcTemplate.query("SELECT " + EVENT_COLUMNS + """
                FROM agent_task_event WHERE task_id = ? ORDER BY seq DESC LIMIT ?
                """, (rs, rowNum) -> mapEvent(rs), taskId, RECENT_EVENT_LIMIT);
        Collections.reverse(rows);
        return rows;
    }

    private AgentTask mapTask(ResultSet rs) throws SQLException {
        Timestamp completedAt = rs.getTimestamp("completed_at");
        return new AgentTask(
                rs.getString("task_id"),
                rs.getString("session_id"),
                rs.getString("user_id"),
                rs.getString("source"),
                TaskState.valueOf(rs.getString("state")),
                Optional.ofNullable(rs.getString("wait_reason")).map(WaitReason::valueOf).orElse(null),
                rs.getInt("current_step"),
                rs.getObject("current_document_version", Integer.class),
                rs.getString("active_session_id") != null,
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                completedAt == null ? null : completedAt.toInstant());
    }

    private AgentTaskEvent mapEvent(ResultSet rs) throws SQLException {
        return new AgentTaskEvent(
                rs.getString("event_id"),
                rs.getString("task_id"),
                rs.getString("step_id"),
                rs.getObject("document_version", Integer.class),
                rs.getString("trace_id"),
                rs.getString("turn_id"),
                rs.getString("type"),
                rs.getLong("duration_ms"),
                rs.getString("status"),
                rs.getString("error_code"),
                readMetadata(rs.getString("metadata")),
                rs.getTimestamp("created_at").toInstant());
    }

    private ProductDocument mapDocument(ResultSet rs) throws SQLException {
        Timestamp confirmedAt = rs.getTimestamp("confirmed_at");
        return new ProductDocument(
                rs.getString("task_id"),
                rs.getInt("document_version"),
                rs.getString("markdown"),
                readJson(rs.getString("sources_json"), SOURCES_TYPE),
                readJson(rs.getString("assumptions_json"), ASSUMPTIONS_TYPE),
                rs.getString("content_hash"),
                rs.getString("confirmed_by"),
                confirmedAt == null ? null : confirmedAt.toInstant(),
                rs.getTimestamp("created_at").toInstant());
    }

    private IllegalArgumentException unknownTask(String taskId) {
        return new IllegalArgumentException("unknown agent task: " + taskId);
    }

    private String writeJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot serialize agent task JSON", ex);
        }
    }

    private JsonNode readMetadata(String json) {
        if (json == null) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot parse agent task event metadata", ex);
        }
    }

    private <T> T readJson(String json, TypeReference<T> type) {
        try {
            return objectMapper.readValue(json == null ? "[]" : json, type);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot parse agent task document JSON", ex);
        }
    }
}
