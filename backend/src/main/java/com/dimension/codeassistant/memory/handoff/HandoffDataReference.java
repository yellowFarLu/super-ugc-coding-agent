package com.dimension.codeassistant.memory.handoff;

import java.time.Instant;

/** 交接清单第三层：关键产物引用与数据引用。 */
public record HandoffDataReference(
        Long refId,
        String taskId,
        String refType,
        String refName,
        String refValue,
        Instant createdAt) {
}
