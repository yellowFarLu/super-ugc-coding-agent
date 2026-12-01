package com.dimension.codeassistant.memory.handoff;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 真实 MySQL 验证 V17 交接清单 4 表的读写 SQL 与 Flyway 迁移。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class HandoffRepositoryIT {

    @Autowired
    private HandoffRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void reset() {
        jdbcTemplate.update("DELETE FROM handoff_executed_node");
        jdbcTemplate.update("DELETE FROM handoff_data_reference");
        jdbcTemplate.update("DELETE FROM handoff_abandoned_path");
        jdbcTemplate.update("DELETE FROM handoff");
    }

    @Test
    void reads_handoff_and_children_by_task_id() {
        insertHandoff("task-1", "user-1", "sess-1", "ACTIVE", "把登录页改成暗色模式",
                "当前目标", "doc-v1", "等待确认", "未解决问题");
        jdbcTemplate.update("""
                INSERT INTO handoff_executed_node (task_id, step_index, node_type, node_summary)
                VALUES ('task-1', 0, 'clarify', '澄清了需求')
                """);
        jdbcTemplate.update("""
                INSERT INTO handoff_data_reference (task_id, ref_type, ref_name, ref_value)
                VALUES ('task-1', 'DOC', '产品文档', '/doc/v1')
                """);
        jdbcTemplate.update("""
                INSERT INTO handoff_abandoned_path (task_id, path_summary, reason)
                VALUES ('task-1', '尝试全局CSS', '影响范围太大')
                """);

        Optional<Handoff> handoff = repository.findByTaskId("task-1");
        assertThat(handoff).isPresent();
        assertThat(handoff.get().originalRequirement()).isEqualTo("把登录页改成暗色模式");
        assertThat(handoff.get().currentGoal()).isEqualTo("当前目标");
        assertThat(handoff.get().confirmedDocVersion()).isEqualTo("doc-v1");
        assertThat(handoff.get().waitingAction()).isEqualTo("等待确认");
        assertThat(handoff.get().openQuestions()).isEqualTo("未解决问题");

        assertThat(repository.listExecutedNodes("task-1"))
                .extracting(HandoffExecutedNode::stepIndex, HandoffExecutedNode::nodeSummary)
                .containsExactly(tuple(0, "澄清了需求"));
        assertThat(repository.listDataReferences("task-1"))
                .extracting(HandoffDataReference::refName, HandoffDataReference::refValue)
                .containsExactly(tuple("产品文档", "/doc/v1"));
        assertThat(repository.listAbandonedPaths("task-1"))
                .extracting(HandoffAbandonedPath::pathSummary, HandoffAbandonedPath::reason)
                .containsExactly(tuple("尝试全局CSS", "影响范围太大"));
    }

    @Test
    void save_executed_node_is_idempotent_and_last_write_wins() {
        repository.saveExecutedNode(new HandoffExecutedNode("task-1", 0, "clarify", "first", null));
        repository.saveExecutedNode(new HandoffExecutedNode("task-1", 0, "clarify", "second", null));

        assertThat(repository.listExecutedNodes("task-1")).hasSize(1);
        assertThat(repository.listExecutedNodes("task-1").get(0).nodeSummary()).isEqualTo("second");
    }

    @Test
    void find_latest_resumable_skips_terminal_status() {
        insertHandoff("task-active", "user-1", "sess-1", "ACTIVE", "需求A", null, null, null, null);
        insertHandoff("task-done", "user-1", "sess-1", "COMPLETED", "需求B", null, null, null, null);
        jdbcTemplate.update("UPDATE handoff SET updated_at = '2026-01-01 00:00:01' WHERE task_id = 'task-active'");
        jdbcTemplate.update("UPDATE handoff SET updated_at = '2026-01-01 00:00:02' WHERE task_id = 'task-done'");

        // COMPLETED 即便更新时间更晚也应被过滤，返回仍可恢复的 ACTIVE
        assertThat(repository.findLatestResumableBySession("sess-1"))
                .get().extracting(Handoff::taskId).isEqualTo("task-active");

        insertHandoff("task-only-done", "user-2", "sess-2", "FAILED", "需求C", null, null, null, null);
        assertThat(repository.findLatestResumableBySession("sess-2")).isEmpty();
        assertThat(repository.findLatestResumableBySession("sess-missing")).isEmpty();
    }

    private void insertHandoff(String taskId, String userId, String sessionId, String status,
                               String originalRequirement, String currentGoal, String confirmedDocVersion,
                               String waitingAction, String openQuestions) {
        jdbcTemplate.update("""
                INSERT INTO handoff (task_id, user_id, session_id, status, original_requirement,
                        current_goal, confirmed_doc_version, waiting_action, open_questions)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, taskId, userId, sessionId, status, originalRequirement, currentGoal,
                confirmedDocVersion, waitingAction, openQuestions);
    }

    private static org.assertj.core.groups.Tuple tuple(Object... values) {
        return org.assertj.core.groups.Tuple.tuple(values);
    }
}
