package com.dimension.codeassistant.memory;

/**
 * 记忆统一入口（设计稿 4.4.6）：聚合短期记忆、用户档案、交接清单、历史事件为单一快照。
 * 接口化便于组装器单测替换为 fake。
 */
public interface MemoryFacade {

    /**
     * 加载当次 prompt 组装的全部记忆。
     *
     * @param sessionId 会话 ID；用户身份由服务端据此解析，不信任客户端声明（设计稿 4.4.7）
     * @param taskId    可选任务 ID；非空时优先渲染该任务交接，否则回退到同会话最近可恢复任务
     * @param intent    当前用户意图（通常为当前消息），用于历史事件向量化召回
     * @param context   当前项目上下文片段，用于历史事件召回增强
     * @return 记忆快照；任一源失败时对应片段为空并记入 {@link MemorySnapshot#degradedSources()}
     */
    MemorySnapshot snapshot(String sessionId, String taskId, String intent, String context);
}
