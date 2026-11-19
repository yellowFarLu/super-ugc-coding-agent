package com.dimension.codeassistant.memory;

import java.util.List;

import org.springframework.stereotype.Service;

/**
 * 分层记忆入口：本期只启用短期记忆，跨会话/跨工程记忆受 MemoryPolicy 合规开关约束。
 */
@Service
public class MemoryService {

    private final ShortTermMemory shortTermMemory;
    private final MemoryPolicy policy;

    public MemoryService(ShortTermMemory shortTermMemory, MemoryPolicy policy) {
        this.shortTermMemory = shortTermMemory;
        this.policy = policy;
    }

    public MemoryBundle load(MemoryContext context) {
        if (context.crossSession()) {
            policy.requireCrossSession();
        }
        if (context.crossProject()) {
            policy.requireCrossProject();
        }
        return new MemoryBundle(shortTermMemory.load(context.sessionId()), List.of());
    }

    public void append(String sessionId, MemoryType type, String content) {
        switch (type) {
            case SHORT_TERM -> shortTermMemory.append(sessionId, content);
            case SESSION_SUMMARY -> {
                policy.requireCrossSession();
                throw new UnsupportedOperationException("session summary memory is not enabled in this release");
            }
            case USER_PROFILE -> {
                policy.requireCrossProject();
                throw new UnsupportedOperationException("user profile memory is not enabled in this release");
            }
        }
    }
}
