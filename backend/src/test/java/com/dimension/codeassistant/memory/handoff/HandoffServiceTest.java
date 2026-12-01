package com.dimension.codeassistant.memory.handoff;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.dimension.codeassistant.taskplan.CheckpointStore;
import com.dimension.codeassistant.taskplan.TaskCheckpoint;
import com.dimension.codeassistant.taskplan.TaskState;
import org.junit.jupiter.api.Test;

class HandoffServiceTest {

    @Test
    void renders_user_original_requirement_as_first_layer() {
        Handoff handoff = handoff("把登录页改成暗色模式");
        // 各层均非空，才能验证「原始需求 → 已执行节点 → 数据引用 → 放弃路径」的固定顺序
        HandoffService service = new HandoffService(fakeRepo(handoff,
                List.of(new HandoffExecutedNode("task-1", 0, "clarify", "澄清了需求", Instant.now())),
                List.of(new HandoffDataReference(1L, "task-1", "DOC", "产品文档", "/doc/v1", Instant.now())),
                List.of(new HandoffAbandonedPath(1L, "task-1", "尝试全局CSS", "影响太大", Instant.now()))),
                fakeCheckpoints());

        String fragment = service.renderFragment("task-1");

        assertThat(fragment).startsWith("【用户原始需求】");
        assertThat(fragment).contains("把登录页改成暗色模式");
        assertThat(fragment.indexOf("把登录页改成暗色模式"))
                .isLessThan(fragment.indexOf("【已执行节点】"));
        assertThat(fragment.indexOf("【已执行节点】"))
                .isLessThan(fragment.indexOf("【数据引用】"));
        assertThat(fragment.indexOf("【数据引用】"))
                .isLessThan(fragment.indexOf("【已放弃路径】"));
    }

    @Test
    void renders_all_four_layers_and_skips_blank_optional_fields() {
        Handoff handoff = new Handoff("task-1", "user-1", "sess-1", "ACTIVE",
                "原始需求", "当前目标", null, null, null, 0, Instant.now(), Instant.now());
        HandoffService service = new HandoffService(
                fakeRepo(handoff,
                        List.of(new HandoffExecutedNode("task-1", 0, "clarify", "澄清了需求", Instant.now())),
                        List.of(new HandoffDataReference(1L, "task-1", "DOC", "产品文档v2", "/doc/v2", Instant.now())),
                        List.of(new HandoffAbandonedPath(1L, "task-1", "尝试改全局CSS", "影响范围太大", Instant.now()))),
                fakeCheckpoints());

        String fragment = service.renderFragment("task-1");

        assertThat(fragment).contains("【用户原始需求】", "【当前目标】", "【已执行节点】", "【数据引用】", "【已放弃路径】");
        assertThat(fragment).contains("澄清了需求", "产品文档v2", "尝试改全局CSS", "影响范围太大");
        assertThat(fragment).doesNotContain("【已确认文档版本】", "【当前等待动作】", "【未解决问题】");
    }

    @Test
    void syncs_executed_nodes_from_task_checkpoints() {
        List<HandoffExecutedNode> written = new ArrayList<>();
        Handoff handoff = handoff("原始需求");
        CheckpointStore checkpoints = new CheckpointStore(null) {
            @Override
            public List<TaskCheckpoint> list(String taskId) {
                return List.of(new TaskCheckpoint("task-1", 0, TaskState.COMPLETED, "{\"step\":\"clarify\"}", Instant.now()),
                        new TaskCheckpoint("task-1", 1, TaskState.COMPLETED, "{\"step\":\"doc\"}", Instant.now()));
            }
        };
        HandoffRepository repo = fakeRepo(handoff, List.of(), List.of(), List.of());
        HandoffRepository capturing = new HandoffRepository() {
            public Optional<Handoff> findByTaskId(String taskId) { return repo.findByTaskId(taskId); }
            public List<HandoffExecutedNode> listExecutedNodes(String taskId) { return repo.listExecutedNodes(taskId); }
            public List<HandoffDataReference> listDataReferences(String taskId) { return repo.listDataReferences(taskId); }
            public List<HandoffAbandonedPath> listAbandonedPaths(String taskId) { return repo.listAbandonedPaths(taskId); }
            public void saveExecutedNode(HandoffExecutedNode node) { written.add(node); }
            public Optional<Handoff> findLatestResumableBySession(String sessionId) { return Optional.empty(); }
        };
        HandoffService service = new HandoffService(capturing, checkpoints);

        String fragment = service.renderFragment("task-1");

        assertThat(written).hasSize(2);
        assertThat(written).extracting(HandoffExecutedNode::stepIndex).containsExactly(0, 1);
        assertThat(fragment).contains("clarify", "doc");
    }

    @Test
    void truncates_to_budget_keeping_original_requirement_first() {
        StringBuilder huge = new StringBuilder();
        for (int i = 0; i < 1000; i++) {
            huge.append("节点内容非常长。");
        }
        Handoff handoff = new Handoff("task-1", "user-1", "sess-1", "ACTIVE",
                "短的原始需求", huge.toString(), null, null, null, 0, Instant.now(), Instant.now());
        // 预算 200：原始需求必须保留，超长当前目标被截断
        HandoffService service = new HandoffService(fakeRepo(handoff, List.of(), List.of(), List.of()), fakeCheckpoints(), 200);

        String fragment = service.renderFragment("task-1");

        assertThat(fragment).contains("【用户原始需求】", "短的原始需求");
        assertThat(fragment).contains("已截断");
        assertThat(fragment.length()).isLessThanOrEqualTo(200 + 16);
    }

    @Test
    void returns_empty_when_no_handoff_or_degraded() {
        HandoffService service = new HandoffService(fakeRepo(null, List.of(), List.of(), List.of()), fakeCheckpoints());

        assertThat(service.renderFragment("task-missing")).isEmpty();

        HandoffRepository throwing = new HandoffRepository() {
            public Optional<Handoff> findByTaskId(String taskId) { throw new IllegalStateException("db down"); }
            public List<HandoffExecutedNode> listExecutedNodes(String taskId) { return List.of(); }
            public List<HandoffDataReference> listDataReferences(String taskId) { return List.of(); }
            public List<HandoffAbandonedPath> listAbandonedPaths(String taskId) { return List.of(); }
            public void saveExecutedNode(HandoffExecutedNode node) { }
            public Optional<Handoff> findLatestResumableBySession(String sessionId) { return Optional.empty(); }
        };
        assertThat(new HandoffService(throwing, fakeCheckpoints()).renderFragment("task-1")).isEmpty();
    }

    private static Handoff handoff(String requirement) {
        return new Handoff("task-1", "user-1", "sess-1", "ACTIVE",
                requirement, "当前目标", "doc-v1", "等待用户确认", "还需确认颜色", 0, Instant.now(), Instant.now());
    }

    private static CheckpointStore fakeCheckpoints() {
        return new CheckpointStore(null) {
            @Override public List<TaskCheckpoint> list(String taskId) { return List.of(); }
        };
    }

    private static HandoffRepository fakeRepo(Handoff handoff, List<HandoffExecutedNode> nodes,
                                              List<HandoffDataReference> refs, List<HandoffAbandonedPath> abandoned) {
        return new HandoffRepository() {
            public Optional<Handoff> findByTaskId(String taskId) { return Optional.ofNullable(handoff); }
            public List<HandoffExecutedNode> listExecutedNodes(String taskId) { return nodes; }
            public List<HandoffDataReference> listDataReferences(String taskId) { return refs; }
            public List<HandoffAbandonedPath> listAbandonedPaths(String taskId) { return abandoned; }
            public void saveExecutedNode(HandoffExecutedNode node) { }
            public Optional<Handoff> findLatestResumableBySession(String sessionId) { return Optional.empty(); }
        };
    }
}
