package com.dimension.codeassistant.memory.historical;

import java.time.Instant;

/**
 * 历史事件元数据（设计稿 4.4.5）：向量存 Milvus，本行存可检索/展示的文本与归属。
 * {@code active=false} 表示软删除，不再进入召回。
 */
public record HistoricalEvent(
        String eventId,
        String userId,
        String sessionId,
        String taskId,
        String intent,
        String summary,
        String eventType,
        Long milvusId,
        String embeddingModel,
        boolean active,
        Instant createdAt,
        Instant updatedAt) {
}
