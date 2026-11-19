package com.dimension.codeassistant.memory;

import java.util.List;

/**
 * 注入给模型的记忆内容：短期记忆始终可用；profile 仅在合规开关打开时非空。
 */
public record MemoryBundle(List<String> shortTerm, List<String> profile) {

    public MemoryBundle {
        shortTerm = List.copyOf(shortTerm == null ? List.of() : shortTerm);
        profile = List.copyOf(profile == null ? List.of() : profile);
    }
}
