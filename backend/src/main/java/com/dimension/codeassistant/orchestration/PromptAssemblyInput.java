package com.dimension.codeassistant.orchestration;

/**
 * 单次 Prompt 组装的输入。记忆（短期/长期）由 MemoryAwarePromptAssembler 在组装时按 sessionId 重新加载，
 * 调用方只需提供非记忆区块：系统规则、项目上下文/已确认结果、知识片段和当前输入。
 *
 * @param sessionId       会话 ID，用于当次加载记忆（服务端据此取用户身份，不信任客户端声明）
 * @param systemRules     区块 1：系统规则、安全边界与当前任务约束
 * @param contextFragment 区块 4：项目上下文、当前产品文档与已确认工具结果
 * @param knowledgeFragment 区块 4：知识检索片段
 * @param currentInput    区块 5：当前用户输入或当前工具结果
 */
public record PromptAssemblyInput(
        String sessionId,
        String systemRules,
        String contextFragment,
        String knowledgeFragment,
        String currentInput
) {
}
