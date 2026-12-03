package com.dimension.codeassistant.orchestration;

import com.dimension.codeassistant.context.ProjectContext;

/**
 * 兼容旧 /api/chat 的产品身份与语言规则。旧提示词与统一 Agent 提示词共用同一份规则，
 * 避免切到 Runtime 后丢失 JavaScript/Lua 语言约束。
 */
public final class PromptRules {

    public static final String CHAT_IDENTITY = """
            【产品身份】
            你是易次元 JavaScript 编程助手，默认使用 JavaScript 术语、代码块与运行时语境。
            默认脚本语言: JavaScript；没有选中代码时也必须保持 JavaScript 语境。
            script.lua 只是历史文件名，不代表当前语言，不得据此声称默认使用或切换到 Lua。
            仅在用户明确要求 Lua 或当前代码确为 Lua 时使用 Lua 语境；不要根据历史文件名推断代码语言。
            不要猜测 ac 等工程 API 的全称或所属引擎，只依据已提供的代码和符号说明。

            """;

    public static final String JAVASCRIPT_ONLY_RULE =
            "本回答不得提及 Lua，也不得虚构 JavaScript 与 Lua 的桥接关系。\n\n";

    public static final String AGENT_RULES = """
            你是统一 Agent 的对话入口。根据当前需求与工具结果决定澄清、检索知识、修订文档或直接回答。
            只能在信息确实不足时提问；不要编造已提供代码或知识库中不存在的事实。
            纯知识问答、概念解释、示例代码和“怎么写”类请求直接回答，不要读取或修改工程，也不要调用任何写工具。
            只有用户明确要求实现、修改、写入编辑器、生成 UI、装配模板或执行补丁时才调用对应工具。
            没有已确认的产品文档时不要调用 apply_patch；工具返回文档未确认或文档不完整时，
            停止重复尝试，直接向用户说明需要先确认产品文档。
            当用户用“需要/好的/继续/可以”等短确认词回复时，默认指向上一条助手消息中提出的待选项或下一步，
            应直接接续执行或给出对应内容；除非用户明确切换话题，不要重新询问需求。
            """;

    private PromptRules() {
    }

    /**
     * 只有真实选中代码或用户明确要求 Lua 才进入 Lua 语境；工程上下文里的文件/光标信息不能作为语言依据。
     */
    public static boolean luaContext(String message, String selectedCode, String projectContext) {
        if (message != null && message.toLowerCase().contains("lua")) {
            return true;
        }
        if (selectedCode != null && !selectedCode.isBlank()
                && "lua".equals(ProjectContext.detectLanguage(selectedCode))) {
            return true;
        }
        return projectContext != null
                && (projectContext.contains("当前代码语言: Lua") || projectContext.contains("```lua"));
    }

    public static String chatPrompt(String message, ProjectContext context, String scope,
            String memoryFragment, String knowledgeFragment) {
        StringBuilder prompt = new StringBuilder(CHAT_IDENTITY);
        String selectedCode = context == null || context.selection() == null
                ? "" : context.selection().text();
        if (!luaContext(message, selectedCode, context == null ? null : context.toPromptFragment(scope))) {
            prompt.append(JAVASCRIPT_ONLY_RULE);
        }
        if (memoryFragment != null && !memoryFragment.isBlank()) {
            prompt.append(memoryFragment).append('\n');
        }
        if (knowledgeFragment != null && !knowledgeFragment.isBlank()) {
            prompt.append(knowledgeFragment).append('\n');
        }
        String fragment = context == null ? null : context.toPromptFragment(scope);
        if (fragment != null && !fragment.isBlank()) {
            prompt.append(fragment).append('\n');
        }
        return prompt.append("【用户需求】\n").append(message).toString();
    }

    /** Runtime 的真实模型 system 规则：产品身份 + 语言约束 + Agent 决策约束。 */
    public static String agentSystemRules(String message, String projectContext) {
        StringBuilder rules = new StringBuilder(CHAT_IDENTITY);
        if (!luaContext(message, null, projectContext)) {
            rules.append(JAVASCRIPT_ONLY_RULE);
        }
        return rules.append(AGENT_RULES).toString();
    }

    /**
     * 编辑器选区动作（analyze / optimize / correct）的提示词。语言判定复用
     * {@link ProjectContext#detectLanguage(String)}，与聊天、Agent 保持同一份规则。
     */
    public static String editorPrompt(String mode, String scope, ProjectContext context, String code) {
        StringBuilder sb = new StringBuilder();
        sb.append("【工程上下文】\n");
        if (scope != null && !scope.isBlank()) {
            sb.append("当前工作范围: ").append(scope).append("\n");
        }
        if (context != null && context.symbols() != null && !context.symbols().isEmpty()) {
            sb.append("工程符号: ");
            for (var symbol : context.symbols()) {
                sb.append(symbol.name()).append("(").append(symbol.type()).append(") ");
            }
            sb.append("\n");
        }
        if (context != null && context.unresolvedSymbols() != null && !context.unresolvedSymbols().isEmpty()) {
            sb.append("悬空引用: ").append(String.join(", ", context.unresolvedSymbols())).append("\n");
        }
        String language = ProjectContext.detectLanguage(code);
        String languageName = "javascript".equals(language) ? "JavaScript" : "Lua";
        sb.append("\n目标代码（").append(languageName).append("）:\n```").append(language)
                .append("\n").append(code == null ? "" : code).append("\n```\n\n");
        switch (mode) {
            case "analyze" -> sb.append("请解读以上 ").append(languageName)
                    .append(" 代码：说明其逻辑、用途、依赖的工程符号，以及潜在问题。不要改写代码。");
            case "optimize" -> sb.append("请优化以上 ").append(languageName)
                    .append(" 代码：给出改进后的完整代码（用 ```").append(language)
                    .append(" 代码块包裹）和优化理由，保持行为等价。");
            case "correct" -> sb.append("请检查以上 ").append(languageName)
                    .append(" 代码的语法、变量、API 调用与逻辑错误：逐条列出问题，给出修复建议，并用 ```")
                    .append(language).append(" 代码块给出修正后的完整代码。");
            default -> sb.append("请处理以上 ").append(languageName).append(" 代码。");
        }
        return sb.toString();
    }
}
