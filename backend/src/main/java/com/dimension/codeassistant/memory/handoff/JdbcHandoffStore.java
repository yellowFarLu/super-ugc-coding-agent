package com.dimension.codeassistant.memory.handoff;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import com.dimension.codeassistant.memory.handoff.HandoffSnapshot.AbandonedPath;
import com.dimension.codeassistant.memory.handoff.HandoffSnapshot.CompletedNode;
import com.dimension.codeassistant.memory.handoff.HandoffSnapshot.DataRef;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcHandoffStore implements HandoffStore {

    private static final String COLUMNS = """
            h.task_id, h.user_id, h.session_id, h.original_request, h.current_goal,
            h.confirmed_document_version, h.waiting_action, h.unresolved_issues_json, h.version
            """;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final TypeReference<List<String>> ISSUES_TYPE = new TypeReference<>() {
    };

    private final JdbcTemplate jdbcTemplate;

    public JdbcHandoffStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    @Transactional
    public void synchronize(HandoffUpdate update) {
        HandoffSnapshot snapshot = update.snapshot();
        Integer ownedTasks = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM agent_task
                WHERE task_id = ? AND user_id = ? AND session_id = ?
                """, Integer.class, snapshot.taskId(), snapshot.userId(), snapshot.sessionId());
        if (ownedTasks == null || ownedTasks == 0) {
            throw new IllegalArgumentException("handoff task identity mismatch: " + snapshot.taskId());
        }
        jdbcTemplate.update("""
                INSERT INTO agent_handoff
                    (task_id, user_id, session_id, original_request, current_goal,
                     confirmed_document_version, waiting_action, unresolved_issues_json,
                     checkpoint_step, version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    current_goal = VALUES(current_goal),
                    confirmed_document_version = VALUES(confirmed_document_version),
                    waiting_action = VALUES(waiting_action),
                    unresolved_issues_json = VALUES(unresolved_issues_json),
                    checkpoint_step = VALUES(checkpoint_step),
                    version = VALUES(version)
                """, snapshot.taskId(), snapshot.userId(), snapshot.sessionId(), snapshot.originalRequest(),
                snapshot.currentGoal(), snapshot.confirmedDocumentVersion(), snapshot.waitingAction(),
                writeIssues(snapshot.unresolvedIssues()), update.checkpointStep(), snapshot.version());

        for (int index = 0; index < snapshot.completedNodes().size(); index++) {
            CompletedNode node = snapshot.completedNodes().get(index);
            jdbcTemplate.update("""
                    INSERT INTO agent_handoff_node (task_id, step_id, ordinal_position, summary)
                    VALUES (?, ?, ?, ?)
                    ON DUPLICATE KEY UPDATE
                        ordinal_position = VALUES(ordinal_position), summary = VALUES(summary)
                    """, snapshot.taskId(), node.stepId(), index, node.summary());
        }
        reconcileChildren("agent_handoff_node", "step_id", snapshot.taskId(),
                snapshot.completedNodes().stream().map(CompletedNode::stepId).toList());
        for (int index = 0; index < snapshot.dataRefs().size(); index++) {
            DataRef ref = snapshot.dataRefs().get(index);
            jdbcTemplate.update("""
                    INSERT INTO agent_handoff_data_ref
                        (task_id, ref_key, ref_type, ref_value, ordinal_position)
                    VALUES (?, ?, ?, ?, ?)
                    ON DUPLICATE KEY UPDATE
                        ref_type = VALUES(ref_type), ref_value = VALUES(ref_value),
                        ordinal_position = VALUES(ordinal_position)
                    """, snapshot.taskId(), ref.refKey(), ref.refType(), ref.refValue(), index);
        }
        reconcileChildren("agent_handoff_data_ref", "ref_key", snapshot.taskId(),
                snapshot.dataRefs().stream().map(DataRef::refKey).toList());
        for (int index = 0; index < snapshot.abandonedPaths().size(); index++) {
            AbandonedPath path = snapshot.abandonedPaths().get(index);
            jdbcTemplate.update("""
                    INSERT INTO agent_handoff_abandoned_path
                        (task_id, path_key, reason, ordinal_position)
                    VALUES (?, ?, ?, ?)
                    ON DUPLICATE KEY UPDATE
                        reason = VALUES(reason), ordinal_position = VALUES(ordinal_position)
                    """, snapshot.taskId(), path.path(), path.reason(), index);
        }
        reconcileChildren("agent_handoff_abandoned_path", "path_key", snapshot.taskId(),
                snapshot.abandonedPaths().stream().map(AbandonedPath::path).toList());
    }

    @Override
    public Optional<HandoffSnapshot> loadForPrompt(String userId, String sessionId, String taskId) {
        List<HandoffSnapshot> rows = jdbcTemplate.query("SELECT " + COLUMNS + """
                FROM agent_handoff h
                JOIN agent_task t ON t.task_id = h.task_id
                    AND t.user_id = h.user_id AND t.session_id = h.session_id
                WHERE h.user_id = ? AND h.session_id = ?
                  AND (t.active_session_id = ?
                       OR (NOT EXISTS (SELECT 1 FROM agent_task active_task
                                       WHERE active_task.active_session_id = ?)
                           AND t.active_session_id IS NULL
                           AND t.state IN ('PENDING', 'RUNNING', 'WAITING_CONFIRM', 'SUSPENDED')))
                ORDER BY CASE
                    WHEN t.active_session_id = ? AND t.task_id = ? THEN 0
                    WHEN t.active_session_id = ? THEN 1
                    ELSE 2
                END, h.updated_at DESC, h.task_id DESC
                LIMIT 1
                """, (rs, rowNum) -> mapMain(rs), userId, sessionId, sessionId, sessionId,
                sessionId, taskId, sessionId);
        return rows.stream().findFirst().map(this::loadChildren);
    }

    @Override
    public HandoffSnapshot requireRecoverable(String taskId) {
        List<HandoffSnapshot> rows = jdbcTemplate.query("SELECT " + COLUMNS + """
                FROM agent_handoff h
                JOIN agent_task t ON t.task_id = h.task_id
                    AND t.user_id = h.user_id AND t.session_id = h.session_id
                WHERE h.task_id = ?
                  AND t.state IN ('PENDING', 'RUNNING', 'WAITING_CONFIRM', 'SUSPENDED')
                LIMIT 1
                """, (rs, rowNum) -> mapMain(rs), taskId);
        if (rows.isEmpty()) {
            throw new IllegalStateException("no recoverable handoff for task: " + taskId);
        }
        return loadChildren(rows.get(0));
    }

    private void reconcileChildren(String table, String keyColumn, String taskId, List<String> keys) {
        if (keys.isEmpty()) {
            jdbcTemplate.update("DELETE FROM " + table + " WHERE task_id = ?", taskId);
            return;
        }
        List<Object> params = new ArrayList<>();
        params.add(taskId);
        params.addAll(keys);
        String placeholders = String.join(", ", Collections.nCopies(keys.size(), "?"));
        jdbcTemplate.update("DELETE FROM " + table + " WHERE task_id = ? AND " + keyColumn
                + " NOT IN (" + placeholders + ")", params.toArray());
    }

    private HandoffSnapshot loadChildren(HandoffSnapshot main) {
        List<CompletedNode> nodes = jdbcTemplate.query("""
                SELECT step_id, summary FROM agent_handoff_node
                WHERE task_id = ? ORDER BY ordinal_position, step_id
                """, (rs, rowNum) -> new CompletedNode(rs.getString("step_id"), rs.getString("summary")),
                main.taskId());
        List<DataRef> refs = jdbcTemplate.query("""
                SELECT ref_key, ref_type, ref_value FROM agent_handoff_data_ref
                WHERE task_id = ? ORDER BY ordinal_position, ref_key
                """, (rs, rowNum) -> new DataRef(
                        rs.getString("ref_key"), rs.getString("ref_type"), rs.getString("ref_value")),
                main.taskId());
        List<AbandonedPath> paths = jdbcTemplate.query("""
                SELECT path_key, reason FROM agent_handoff_abandoned_path
                WHERE task_id = ? ORDER BY ordinal_position, path_key
                """, (rs, rowNum) -> new AbandonedPath(rs.getString("path_key"), rs.getString("reason")),
                main.taskId());
        return new HandoffSnapshot(main.taskId(), main.userId(), main.sessionId(), main.originalRequest(),
                main.currentGoal(), main.confirmedDocumentVersion(), nodes, refs, main.waitingAction(),
                main.unresolvedIssues(), paths, main.version());
    }

    private HandoffSnapshot mapMain(ResultSet rs) throws SQLException {
        return new HandoffSnapshot(
                rs.getString("task_id"), rs.getString("user_id"), rs.getString("session_id"),
                rs.getString("original_request"), rs.getString("current_goal"),
                rs.getObject("confirmed_document_version", Integer.class), List.of(), List.of(),
                rs.getString("waiting_action"), readIssues(rs.getString("unresolved_issues_json")),
                List.of(), rs.getLong("version"));
    }

    private String writeIssues(List<String> issues) {
        try {
            return OBJECT_MAPPER.writeValueAsString(issues);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot serialize handoff unresolved issues", ex);
        }
    }

    private List<String> readIssues(String json) {
        try {
            return OBJECT_MAPPER.readValue(json, ISSUES_TYPE);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot parse handoff unresolved issues", ex);
        }
    }
}
