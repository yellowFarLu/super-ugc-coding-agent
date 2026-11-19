package com.dimension.codeassistant.memory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 记忆合规开关：跨会话/跨工程默认关闭，只有显式配置打开后才允许读写。
 */
@Component
public class MemoryPolicy {

    private final boolean crossSessionEnabled;
    private final boolean crossProjectEnabled;

    public MemoryPolicy(
            @Value("${assistant.memory.cross-session-enabled:false}") boolean crossSessionEnabled,
            @Value("${assistant.memory.cross-project-enabled:false}") boolean crossProjectEnabled) {
        this.crossSessionEnabled = crossSessionEnabled;
        this.crossProjectEnabled = crossProjectEnabled;
    }

    public boolean crossSessionEnabled() {
        return crossSessionEnabled;
    }

    public boolean crossProjectEnabled() {
        return crossProjectEnabled;
    }

    public void requireCrossSession() {
        if (!crossSessionEnabled) {
            throw new MemoryAccessDeniedException("cross-session memory is disabled by policy");
        }
    }

    public void requireCrossProject() {
        if (!crossProjectEnabled) {
            throw new MemoryAccessDeniedException("cross-project memory is disabled by policy");
        }
    }
}
