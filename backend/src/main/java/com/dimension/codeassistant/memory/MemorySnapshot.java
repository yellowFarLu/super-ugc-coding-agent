package com.dimension.codeassistant.memory;

import java.util.List;
import java.util.Set;

/**
 * 一次 prompt 组装所需的全部记忆快照（设计稿 4.4.6）。
 *
 * <p>聚合 4 类记忆：短期记忆轮次、用户档案、交接清单、历史事件；并附带版本指纹、命中条数、
 * 是否截断、降级来源集合，供组装器渲染与可观测性消费。
 *
 * <p>所有片段为 null 时归一化为空，调用方无需再判空。
 */
public record MemorySnapshot(
        List<String> shortTermTurns,
        String userProfile,
        String handoff,
        String historicalEvents,
        String version,
        int hitCount,
        boolean truncated,
        Set<String> degradedSources
) {

    public MemorySnapshot {
        shortTermTurns = shortTermTurns == null ? List.of() : List.copyOf(shortTermTurns);
        if (userProfile == null) {
            userProfile = "";
        }
        if (handoff == null) {
            handoff = "";
        }
        if (historicalEvents == null) {
            historicalEvents = "";
        }
        if (version == null) {
            version = "";
        }
        degradedSources = degradedSources == null ? Set.of() : Set.copyOf(degradedSources);
    }
}
