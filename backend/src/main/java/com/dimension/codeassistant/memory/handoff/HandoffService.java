package com.dimension.codeassistant.memory.handoff;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.dimension.codeassistant.taskplan.CheckpointStore;
import com.dimension.codeassistant.taskplan.TaskCheckpoint;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 交接清单（长期记忆二，设计稿 4.4.4）：按 taskId 聚合 4 层结构并渲染为 prompt 片段。
 *
 * <p>渲染顺序固定：第一层「用户原始需求」→ 当前目标 / 已确认文档版本 / 当前等待动作 /
 * 未解决问题 → 已执行节点 → 数据引用 → 已放弃路径。空白可选层跳过。
 *
 * <p>「已执行节点」与 {@link CheckpointStore} 同步：渲染前把 checkpoint 中有但交接表缺失的
 * 步骤镜像写入，保证任务恢复时已执行步骤可见。
 *
 * <p>受字符预算约束（默认 4000），超出时截断；因原始需求渲染在最前，截断时天然保留。
 * 读取或同步失败时降级为空片段，不阻断无状态问答（设计稿 4.4.7）。
 */
@Service
public class HandoffService {

    private static final Logger log = LoggerFactory.getLogger(HandoffService.class);

    static final int DEFAULT_BUDGET_CHARS = 4000;
    private static final String TRUNCATED_MARKER = "\n...（已截断）";

    private final HandoffRepository repository;
    private final CheckpointStore checkpointStore;
    private final int budgetChars;

    @Autowired
    public HandoffService(HandoffRepository repository, CheckpointStore checkpointStore) {
        this(repository, checkpointStore, DEFAULT_BUDGET_CHARS);
    }

    HandoffService(HandoffRepository repository, CheckpointStore checkpointStore, int budgetChars) {
        this.repository = repository;
        this.checkpointStore = checkpointStore;
        this.budgetChars = budgetChars;
    }

    /**
     * 渲染指定任务的交接清单 prompt 片段；无交接或降级时返回空串。
     */
    public String renderFragment(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return "";
        }
        try {
            Optional<Handoff> handoff = repository.findByTaskId(taskId);
            if (handoff.isEmpty()) {
                return "";
            }
            List<HandoffExecutedNode> nodes = syncFromCheckpoints(taskId);
            List<HandoffDataReference> refs = repository.listDataReferences(taskId);
            List<HandoffAbandonedPath> abandoned = repository.listAbandonedPaths(taskId);
            return truncate(buildFragment(handoff.get(), nodes, refs, abandoned));
        } catch (Exception ex) {
            log.warn("handoff render degraded to empty for task {}: {}", taskId, ex.getMessage());
            return "";
        }
    }

    /**
     * 渲染同会话最近一个仍可恢复（非 COMPLETED/FAILED/CANCELLED）任务的交接片段；
     * 无任务或降级时返回空串。供 MemoryFacade 在未显式传入 taskId 时回退使用。
     */
    public String renderFragmentForSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return "";
        }
        try {
            return repository.findLatestResumableBySession(sessionId)
                    .map(handoff -> renderFragment(handoff.taskId()))
                    .orElse("");
        } catch (Exception ex) {
            log.warn("handoff session lookup degraded for session {}: {}", sessionId, ex.getMessage());
            return "";
        }
    }

    /**
     * 把 checkpoint 中尚未镜像到交接表的步骤写入，返回「已存在 + 新同步」合并后的已执行节点列表。
     */
    private List<HandoffExecutedNode> syncFromCheckpoints(String taskId) {
        List<HandoffExecutedNode> existing = repository.listExecutedNodes(taskId);
        Set<Integer> seen = new LinkedHashSet<>();
        List<HandoffExecutedNode> merged = new ArrayList<>();
        for (HandoffExecutedNode node : existing) {
            if (seen.add(node.stepIndex())) {
                merged.add(node);
            }
        }
        if (checkpointStore != null) {
            for (TaskCheckpoint cp : checkpointStore.list(taskId)) {
                if (!seen.add(cp.stepIndex())) {
                    continue;
                }
                HandoffExecutedNode node = new HandoffExecutedNode(
                        taskId, cp.stepIndex(), cp.state() == null ? null : cp.state().name(),
                        cp.payloadJson(), Instant.now());
                repository.saveExecutedNode(node);
                merged.add(node);
            }
        }
        merged.sort((a, b) -> Integer.compare(a.stepIndex(), b.stepIndex()));
        return merged;
    }

    private String buildFragment(Handoff handoff, List<HandoffExecutedNode> nodes,
                                 List<HandoffDataReference> refs, List<HandoffAbandonedPath> abandoned) {
        StringBuilder sb = new StringBuilder();
        appendSection(sb, "用户原始需求", handoff.originalRequirement());
        appendSection(sb, "当前目标", handoff.currentGoal());
        appendSection(sb, "已确认文档版本", handoff.confirmedDocVersion());
        appendSection(sb, "当前等待动作", handoff.waitingAction());
        appendSection(sb, "未解决问题", handoff.openQuestions());
        appendSection(sb, "已执行节点", nodeBody(nodes));
        appendSection(sb, "数据引用", refBody(refs));
        appendSection(sb, "已放弃路径", abandonedBody(abandoned));
        return sb.toString();
    }

    private void appendSection(StringBuilder sb, String label, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') {
            sb.append('\n');
        }
        sb.append("【").append(label).append("】\n").append(value);
        if (!value.endsWith("\n")) {
            sb.append('\n');
        }
    }

    private String nodeBody(List<HandoffExecutedNode> nodes) {
        if (nodes == null || nodes.isEmpty()) {
            return "";
        }
        StringBuilder body = new StringBuilder();
        for (HandoffExecutedNode node : nodes) {
            body.append("- ");
            if (node.nodeType() != null && !node.nodeType().isBlank()) {
                body.append('[').append(node.nodeType()).append("] ");
            }
            body.append(node.nodeSummary() == null ? "" : node.nodeSummary()).append('\n');
        }
        return body.toString().stripTrailing();
    }

    private String refBody(List<HandoffDataReference> refs) {
        if (refs == null || refs.isEmpty()) {
            return "";
        }
        StringBuilder body = new StringBuilder();
        for (HandoffDataReference ref : refs) {
            body.append("- ");
            String name = ref.refName();
            String value = ref.refValue();
            if (name != null && !name.isBlank()) {
                body.append(name);
                if (value != null && !value.isBlank()) {
                    body.append("（").append(value).append("）");
                }
            } else if (value != null) {
                body.append(value);
            }
            body.append('\n');
        }
        return body.toString().stripTrailing();
    }

    private String abandonedBody(List<HandoffAbandonedPath> abandoned) {
        if (abandoned == null || abandoned.isEmpty()) {
            return "";
        }
        StringBuilder body = new StringBuilder();
        for (HandoffAbandonedPath path : abandoned) {
            body.append("- ");
            String summary = path.pathSummary();
            String reason = path.reason();
            if (summary != null && !summary.isBlank()) {
                body.append(summary);
                if (reason != null && !reason.isBlank()) {
                    body.append("：").append(reason);
                }
            } else if (reason != null) {
                body.append(reason);
            }
            body.append('\n');
        }
        return body.toString().stripTrailing();
    }

    private String truncate(String fragment) {
        if (fragment == null || fragment.length() <= budgetChars) {
            return fragment;
        }
        return fragment.substring(0, budgetChars) + TRUNCATED_MARKER;
    }
}
