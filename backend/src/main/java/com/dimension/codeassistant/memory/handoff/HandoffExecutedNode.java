package com.dimension.codeassistant.memory.handoff;

import java.time.Instant;

/** 交接清单第二层：已执行节点，与 task_checkpoint 同步。 */
public record HandoffExecutedNode(
        String taskId,
        int stepIndex,
        String nodeType,
        String nodeSummary,
        Instant createdAt) {
}
