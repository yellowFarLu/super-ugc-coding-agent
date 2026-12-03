package com.dimension.codeassistant.agent.runtime;

/**
 * 统一任务启动命令。{@code userId} 只用于已有页面的直接提交（DirectUserActionAdapter）
 * 保留旧请求体声明的操作者身份；普通 Runtime 任务必须为 null，身份始终以服务端会话为准。
 * {@code isolated} 表示非会话任务（如编辑器动作）：任务与检查点照常持久化，但不要求会话存在，
 * 不写聊天消息/短期记忆/提炼任务，不跑范围守卫，也不向模型提供业务工具。
 */
public record StartTask(
        String sessionId,
        String source,
        String message,
        String scope,
        String image,
        String projectId,
        String projectContext,
        String userId,
        boolean isolated) {

    public StartTask(String sessionId, String source, String message, String scope, String image,
            String projectId, String projectContext, String userId) {
        this(sessionId, source, message, scope, image, projectId, projectContext, userId, false);
    }

    public StartTask(String sessionId, String source, String message, String scope, String image,
            String projectId, String projectContext) {
        this(sessionId, source, message, scope, image, projectId, projectContext, null, false);
    }

    public StartTask(String sessionId, String source, String message, String scope, String image,
            String projectId) {
        this(sessionId, source, message, scope, image, projectId, null, null, false);
    }
}
