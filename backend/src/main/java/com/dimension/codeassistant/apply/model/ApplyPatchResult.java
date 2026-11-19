package com.dimension.codeassistant.apply.model;

import java.util.List;

/**
 * 应用结果：成功时带回快照与 ApplyRecord 标识；失败时带回冲突明细。
 */
public record ApplyPatchResult(
        boolean applied,
        String snapshotId,
        String applyRecordId,
        List<String> conflicts) {

    public ApplyPatchResult {
        conflicts = List.copyOf(conflicts == null ? List.of() : conflicts);
    }
}
