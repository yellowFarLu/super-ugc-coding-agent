package com.dimension.codeassistant.knowledge.governance;

import java.time.Instant;

/**
 * Task 5：知识冲突治理项（只读视图）。
 * <p>
 * 来自 wiki-Agent {@code GET /api/conflicts} 的 {@code ConflictResolutionEntity}，
 * 附加治理注解：{@code recommendedResolution=KEEP_BOTH}（冲突双方整组保留，不自动选边），
 * {@code annotation=CONFLICT}（标记为待人工裁决的冲突）。
 */
public record ConflictItem(
        Long id,
        String chunkIdA,
        String chunkIdB,
        Double similarity,
        String domainTag,
        String subDomainTag,
        String status,
        String resolution,
        String resolutionHint,
        String source,
        Instant detectedAt,
        String recommendedResolution,
        String annotation) {

    public static final String KEEP_BOTH = "KEEP_BOTH";
    public static final String ANNOTATION_CONFLICT = "CONFLICT";
}
