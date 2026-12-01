package com.dimension.codeassistant.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.List;

import com.dimension.codeassistant.context.ProjectContext;
import com.dimension.codeassistant.context.model.CursorContext;
import com.dimension.codeassistant.memory.MemoryFacade;
import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.Selection;
import org.junit.jupiter.api.Test;

class PromptLanguageTest {

    private final MemoryAwarePromptAssembler assembler = new MemoryAwarePromptAssembler((MemoryFacade) null);

    @Test
    void chat_identity_defaults_to_javascript_for_users() {
        ProjectContext context = new ProjectContext(
                new CursorContext("script.lua", new Position(0, 0)),
                new Selection(new Position(0, 0), new Position(0, 0), ""), List.of(), List.of());
        ChatRequest request = new ChatRequest("session-js", "用一句话介绍你自己", null, null);

        String prompt = assembleChatPrompt(request, context, "");

        assertThat(prompt).contains("JavaScript 编程助手", "默认脚本语言: JavaScript");
        assertThat(prompt).contains("script.lua 只是历史文件名", "本回答不得提及 Lua，也不得虚构 JavaScript 与 Lua 的桥接关系");
        assertThat(prompt).doesNotContain("Lua 编程助手");
    }

    @Test
    void chat_context_labels_selected_psd_code_as_javascript() {
        ProjectContext context = context("const resource = \"ui.png\";\nawait ac.createImage({ resId: resource });");
        ChatRequest request = new ChatRequest("session-js", "分析这段代码", null, null);

        String prompt = assembleChatPrompt(request, context, "");

        assertThat(prompt).contains("当前代码语言: JavaScript", "```javascript");
        assertThat(prompt).doesNotContain("```lua");
    }

    @Test
    void chat_prompt_follows_assembler_block_order_with_memory_last_before_input() {
        ProjectContext context = context("const x = 1;");
        ChatRequest request = new ChatRequest("session-js", "用户的问题", null, null);

        String prompt = assembleChatPrompt(request, context, "知识片段");

        assertThat(prompt.indexOf("JavaScript 编程助手")).isLessThan(prompt.indexOf("知识片段"));
        assertThat(prompt.indexOf("知识片段")).isLessThan(prompt.indexOf("【当前输入】"));
        assertThat(prompt.indexOf("【当前输入】")).isLessThan(prompt.indexOf("用户的问题"));
    }

    @Test
    void editor_analysis_uses_javascript_instead_of_hardcoded_lua() throws Exception {
        EditorActionService service = new EditorActionService(null, null, null, null);
        String code = "const resource = \"ui.png\";\nawait ac.createImage({ resId: resource });";

        String prompt = invokeEditorPrompt(service, "analyze", context(code), code);

        assertThat(prompt).contains("```javascript", "请解读以上 JavaScript 代码");
        assertThat(prompt).doesNotContain("```lua", "请解读以上 Lua 代码");
    }

    @Test
    void editor_analysis_keeps_explicit_lua_support() throws Exception {
        EditorActionService service = new EditorActionService(null, null, null, null);
        String code = "local hp = 100\nprint(hp)";

        String prompt = invokeEditorPrompt(service, "analyze", context(code), code);

        assertThat(prompt).contains("```lua", "请解读以上 Lua 代码");
    }

    private static ProjectContext context(String code) {
        return new ProjectContext(
                new CursorContext("script.lua", new Position(0, 0)),
                new Selection(new Position(0, 0), new Position(0, code.length()), code),
                List.of(), List.of());
    }

    /** 通过真实的 MemoryAwarePromptAssembler 组装 chat prompt（与生产路径一致），不反射私有方法。 */
    private String assembleChatPrompt(ChatRequest request, ProjectContext context, String knowledgeFragment) {
        String systemRules = AssistantChatService.chatSystemRules(request, context);
        String contextFragment = context == null ? null : context.toPromptFragment(request.scope());
        return assembler.assemble(new PromptAssemblyInput(
                request.sessionId(), systemRules, contextFragment, knowledgeFragment, request.message()));
    }

    private static String invokeEditorPrompt(EditorActionService service, String mode,
                                             ProjectContext context, String code) throws Exception {
        Method method = EditorActionService.class.getDeclaredMethod(
                "buildPrompt", String.class, String.class, ProjectContext.class, String.class);
        method.setAccessible(true);
        return (String) method.invoke(service, mode, null, context, code);
    }
}
