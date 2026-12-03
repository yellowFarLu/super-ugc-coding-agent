package com.dimension.codeassistant.memory.handoff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.List;

import com.dimension.codeassistant.memory.handoff.HandoffSnapshot.AbandonedPath;
import com.dimension.codeassistant.memory.handoff.HandoffSnapshot.CompletedNode;
import com.dimension.codeassistant.memory.handoff.HandoffSnapshot.DataRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 真实 MySQL 验证交接清单的完整往返、恢复隔离和事务边界。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class HandoffStoreIT {

    @Autowired
    private HandoffStore store;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void reset() {
        for (String table : List.of("agent_handoff_node", "agent_handoff_data_ref",
                "agent_handoff_abandoned_path", "agent_handoff")) {
            jdbcTemplate.update("DELETE FROM " + table + " WHERE task_id LIKE 'handoff-it-%'");
        }
        jdbcTemplate.update("DELETE FROM agent_task WHERE task_id LIKE 'handoff-it-%'");
    }

    @Test
    void synchronize_round_trips_all_handoff_tables_without_duplicate_nodes_or_refs() {
        createTask("handoff-it-roundtrip", "handoff-session", "SUSPENDED", null);
        HandoffSnapshot snapshot = new HandoffSnapshot(
                "handoff-it-roundtrip", "handoff-user", "handoff-session",
                "原始需求", "当前目标", 3,
                List.of(new CompletedNode("step-1", "检索完成"), new CompletedNode("step-2", "页面生成")),
                List.of(new DataRef("artifact-home", "ARTIFACT", "editor://home"),
                        new DataRef("source-data", "DATA", "mysql://source")),
                "WAITING_CONFIRM", List.of("待确认移动端布局"),
                List.of(new AbandonedPath("直接覆盖", "会丢失原内容")), 4);

        store.synchronize(new HandoffUpdate(snapshot, 7));
        store.synchronize(new HandoffUpdate(snapshot, 7));

        assertThat(store.requireRecoverable("handoff-it-roundtrip")).isEqualTo(snapshot);
        assertThat(count("agent_handoff_node", "handoff-it-roundtrip")).isEqualTo(2);
        assertThat(count("agent_handoff_data_ref", "handoff-it-roundtrip")).isEqualTo(2);
        assertThat(count("agent_handoff_abandoned_path", "handoff-it-roundtrip")).isEqualTo(1);
    }

    @Test
    void synchronize_reconciles_shorter_and_reordered_child_lists() {
        createTask("handoff-it-reconcile", "handoff-session", "SUSPENDED", null);
        HandoffSnapshot initial = snapshotWithChildren("handoff-it-reconcile",
                List.of(new CompletedNode("step-1", "一"), new CompletedNode("step-2", "二"),
                        new CompletedNode("step-3", "三")),
                List.of(new DataRef("ref-a", "DATA", "A"), new DataRef("ref-b", "DATA", "B"),
                        new DataRef("ref-c", "DATA", "C")),
                List.of(new AbandonedPath("path-a", "A"), new AbandonedPath("path-b", "B"),
                        new AbandonedPath("path-c", "C")), 1);
        HandoffSnapshot shortenedAndReordered = snapshotWithChildren("handoff-it-reconcile",
                List.of(new CompletedNode("step-3", "三-新"), new CompletedNode("step-1", "一")),
                List.of(new DataRef("ref-c", "DATA", "C-新"), new DataRef("ref-a", "DATA", "A")),
                List.of(new AbandonedPath("path-c", "C"), new AbandonedPath("path-a", "A")), 2);

        store.synchronize(new HandoffUpdate(initial, 1));
        store.synchronize(new HandoffUpdate(shortenedAndReordered, 2));

        assertThat(store.requireRecoverable("handoff-it-reconcile")).isEqualTo(shortenedAndReordered);
        assertThat(count("agent_handoff_node", "handoff-it-reconcile")).isEqualTo(2);
        assertThat(count("agent_handoff_data_ref", "handoff-it-reconcile")).isEqualTo(2);
        assertThat(count("agent_handoff_abandoned_path", "handoff-it-reconcile")).isEqualTo(2);
    }

    @Test
    void synchronize_reconciles_empty_child_lists() {
        createTask("handoff-it-clear", "handoff-session", "SUSPENDED", null);
        HandoffSnapshot initial = snapshotWithChildren("handoff-it-clear",
                List.of(new CompletedNode("step-1", "一")),
                List.of(new DataRef("ref-a", "DATA", "A")),
                List.of(new AbandonedPath("path-a", "A")), 1);
        HandoffSnapshot cleared = snapshot("handoff-it-clear", "handoff-session", "清空", 2);

        store.synchronize(new HandoffUpdate(initial, 1));
        store.synchronize(new HandoffUpdate(cleared, 2));

        assertThat(store.requireRecoverable("handoff-it-clear")).isEqualTo(cleared);
        assertThat(count("agent_handoff_node", "handoff-it-clear")).isZero();
        assertThat(count("agent_handoff_data_ref", "handoff-it-clear")).isZero();
        assertThat(count("agent_handoff_abandoned_path", "handoff-it-clear")).isZero();
    }

    @Test
    void synchronize_preserves_original_request_and_updates_current_context() {
        createTask("handoff-it-original", "handoff-session", "SUSPENDED", null);
        HandoffSnapshot original = snapshot("handoff-it-original", "handoff-session", "最初需求", 1);
        HandoffSnapshot answered = new HandoffSnapshot(
                "handoff-it-original", "handoff-user", "handoff-session",
                "后续回答", "更新后的目标", 8, List.of(), List.of(), null, List.of(), List.of(), 2);

        store.synchronize(new HandoffUpdate(original, 0));
        store.synchronize(new HandoffUpdate(answered, 1));

        HandoffSnapshot restored = store.requireRecoverable("handoff-it-original");
        assertThat(restored.originalRequest()).isEqualTo("需求-handoff-it-original");
        assertThat(restored.currentGoal()).isEqualTo("更新后的目标");
        assertThat(restored.confirmedDocumentVersion()).isEqualTo(8);
        assertThat(restored.version()).isEqualTo(2);
    }

    @Test
    void load_for_prompt_prefers_active_task_then_latest_recoverable_task_in_same_session() {
        createTask("handoff-it-active", "handoff-session", "RUNNING", "handoff-session");
        createTask("handoff-it-old", "handoff-session", "SUSPENDED", null);
        createTask("handoff-it-new", "handoff-session", "WAITING_CONFIRM", null);
        createTask("handoff-it-other", "other-session", "RUNNING", "other-session");
        store.synchronize(new HandoffUpdate(snapshot("handoff-it-active", "handoff-session", "活动任务", 1), 1));
        store.synchronize(new HandoffUpdate(snapshot("handoff-it-old", "handoff-session", "旧任务", 1), 1));
        store.synchronize(new HandoffUpdate(snapshot("handoff-it-new", "handoff-session", "新任务", 1), 2));
        store.synchronize(new HandoffUpdate(snapshot("handoff-it-other", "other-session", "其他会话", 1), 1));
        setHandoffUpdatedAt("handoff-it-active", "2026-01-01 00:00:00");
        setHandoffUpdatedAt("handoff-it-old", "2026-01-03 00:00:00");
        setHandoffUpdatedAt("handoff-it-new", "2026-01-02 00:00:00");

        assertThat(store.loadForPrompt("handoff-user", "handoff-session", "handoff-it-old"))
                .get().extracting(HandoffSnapshot::taskId).isEqualTo("handoff-it-active");

        jdbcTemplate.update("""
                UPDATE agent_task SET state = 'COMPLETED', active_session_id = NULL
                WHERE task_id = 'handoff-it-active'
                """);
        assertThat(store.loadForPrompt("handoff-user", "handoff-session", "handoff-it-active"))
                .get().extracting(HandoffSnapshot::taskId).isEqualTo("handoff-it-old");
        assertThat(store.loadForPrompt("handoff-user", "missing-session", "handoff-it-other")).isEmpty();
        assertThatThrownBy(() -> store.requireRecoverable("handoff-it-active"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("handoff-it-active");
    }

    @Test
    void load_for_prompt_returns_empty_when_active_task_has_no_handoff() {
        createTask("handoff-it-unsynced-active", "handoff-session", "RUNNING", "handoff-session");
        createTask("handoff-it-recoverable-old", "handoff-session", "SUSPENDED", null);
        store.synchronize(new HandoffUpdate(
                snapshot("handoff-it-recoverable-old", "handoff-session", "旧任务", 1), 1));

        assertThat(store.loadForPrompt("handoff-user", "handoff-session", "handoff-it-unsynced-active"))
                .isEmpty();
    }

    @Test
    void synchronize_rejects_unknown_task_and_cross_user_or_session_identity() {
        createTask("handoff-it-owned", "handoff-session", "SUSPENDED", null);
        HandoffSnapshot forged = new HandoffSnapshot(
                "handoff-it-owned", "attacker-user", "attacker-session", "伪造需求", "伪造目标",
                null, List.of(), List.of(), null, List.of(), List.of(), 1);

        assertThatThrownBy(() -> store.synchronize(new HandoffUpdate(forged, 0)))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("handoff-it-owned");
        assertThat(count("agent_handoff", "handoff-it-owned")).isZero();
        assertThatThrownBy(() -> store.synchronize(new HandoffUpdate(
                snapshot("handoff-it-missing", "handoff-session", "不存在", 1), 0)))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("handoff-it-missing");
        assertThat(count("agent_handoff", "handoff-it-missing")).isZero();
    }

    @Test
    void recoverable_reads_reject_handoff_task_identity_mismatch() {
        createTask("handoff-it-mismatch", "handoff-session", "SUSPENDED", null);
        jdbcTemplate.update("""
                INSERT INTO agent_handoff
                    (task_id, user_id, session_id, original_request, unresolved_issues_json,
                     checkpoint_step, version)
                VALUES ('handoff-it-mismatch', 'attacker-user', 'attacker-session',
                        '伪造需求', '[]', 0, 1)
                """);

        assertThatThrownBy(() -> store.requireRecoverable("handoff-it-mismatch"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("handoff-it-mismatch");
        assertThat(store.loadForPrompt("attacker-user", "attacker-session", "handoff-it-mismatch")).isEmpty();
    }

    @Test
    void synchronize_participates_in_existing_transaction() {
        createTask("handoff-it-rollback", "handoff-session", "SUSPENDED", null);
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);

        transaction.executeWithoutResult(status -> {
            store.synchronize(new HandoffUpdate(
                    snapshot("handoff-it-rollback", "handoff-session", "待回滚", 1), 1));
            status.setRollbackOnly();
        });

        assertThat(count("agent_handoff", "handoff-it-rollback")).isZero();
        assertThatThrownBy(() -> store.requireRecoverable("handoff-it-rollback"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("handoff-it-rollback");
    }

    @Test
    void require_recoverable_propagates_database_failure() {
        JdbcHandoffStore unavailable = new JdbcHandoffStore(new JdbcTemplate(new UnavailableDataSource()));

        assertThatThrownBy(() -> unavailable.requireRecoverable("handoff-it-unavailable"))
                .isInstanceOf(DataAccessException.class)
                .hasRootCauseInstanceOf(SQLTransientConnectionException.class);
    }

    private HandoffSnapshot snapshot(String taskId, String sessionId, String goal, long version) {
        return new HandoffSnapshot(taskId, "handoff-user", sessionId, "需求-" + taskId, goal,
                null, List.of(), List.of(), null, List.of(), List.of(), version);
    }

    private HandoffSnapshot snapshotWithChildren(String taskId, List<CompletedNode> nodes,
                                                  List<DataRef> refs, List<AbandonedPath> paths, long version) {
        return new HandoffSnapshot(taskId, "handoff-user", "handoff-session", "需求-" + taskId, "子表",
                null, nodes, refs, null, List.of(), paths, version);
    }

    private void createTask(String taskId, String sessionId, String state, String activeSessionId) {
        jdbcTemplate.update("""
                INSERT INTO agent_task
                    (task_id, session_id, user_id, source, original_request, state, active_session_id)
                VALUES (?, ?, 'handoff-user', 'TEST', ?, ?, ?)
                """, taskId, sessionId, "需求-" + taskId, state, activeSessionId);
    }

    private void setHandoffUpdatedAt(String taskId, String timestamp) {
        jdbcTemplate.update("UPDATE agent_handoff SET updated_at = ? WHERE task_id = ?", timestamp, taskId);
    }

    private int count(String table, String taskId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE task_id = ?", Integer.class, taskId);
        return count == null ? 0 : count;
    }

    private static final class UnavailableDataSource extends AbstractDataSource {
        @Override
        public Connection getConnection() throws SQLException {
            throw new SQLTransientConnectionException("database unavailable");
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            throw new SQLTransientConnectionException("database unavailable");
        }
    }
}
