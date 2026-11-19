package com.dimension.codeassistant.knowledge;

import java.util.List;

/**
 * Task 2：知识检索结果。confidence 取值：HIGH / LOW / CONFLICT / DEGRADED。
 * DEGRADED 表示 REST 不可达/超时/非 2xx，由客户端兜底，不抛错阻断 Agent。
 */
public record KnowledgeResult(List<KnowledgeSource> sources, String context,
                              boolean conflict, String confidence) {

    public static final String HIGH = "HIGH";
    public static final String LOW = "LOW";
    public static final String CONFLICT = "CONFLICT";
    public static final String DEGRADED = "DEGRADED";

    public static KnowledgeResult degraded() {
        return new KnowledgeResult(List.of(), "", false, DEGRADED);
    }

    public boolean isDegraded() {
        return DEGRADED.equals(confidence);
    }
}
