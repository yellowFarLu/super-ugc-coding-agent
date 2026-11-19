package com.dimension.codeassistant.snapshot;

/**
 * 创建快照的输入。expectedVersion 非空时启用乐观锁（并发写入保护）。
 */
public record SnapshotDraft(
        String projectId,
        String beforeCode,
        String afterCode,
        String variablesJson,
        String assetsJson,
        String sourceSessionId,
        String traceId,
        Long expectedVersion,
        String revertedFrom) {
}
