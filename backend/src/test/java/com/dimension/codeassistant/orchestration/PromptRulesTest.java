package com.dimension.codeassistant.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import com.dimension.codeassistant.context.ProjectContext;
import com.dimension.codeassistant.context.model.CursorContext;
import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.Selection;
import java.util.List;
import org.junit.jupiter.api.Test;

class PromptRulesTest {

    private static final String LUA_CODE = "local count = 1\nprint(count)";

    @Test
    void no_selection_keeps_javascript_only_rule() {
        ProjectContext context = new ProjectContext(
                new CursorContext("script.lua", new Position(0, 0)), null, List.of(), List.of());

        String prompt = PromptRules.chatPrompt("写一个按钮", context, null, null, null);
        String systemRules = PromptRules.agentSystemRules("写一个按钮", context.toPromptFragment(null));

        assertThat(prompt).contains(PromptRules.JAVASCRIPT_ONLY_RULE);
        assertThat(systemRules).contains(PromptRules.JAVASCRIPT_ONLY_RULE);
    }

    @Test
    void lua_selection_allows_lua_context() {
        ProjectContext context = new ProjectContext(
                new CursorContext("script.lua", new Position(0, 0)),
                new Selection(new Position(0, 0), new Position(0, LUA_CODE.length()), LUA_CODE),
                List.of(), List.of());

        String prompt = PromptRules.chatPrompt("写一个按钮", context, null, null, null);
        String systemRules = PromptRules.agentSystemRules("写一个按钮", context.toPromptFragment(null));

        assertThat(prompt).doesNotContain(PromptRules.JAVASCRIPT_ONLY_RULE);
        assertThat(systemRules).doesNotContain(PromptRules.JAVASCRIPT_ONLY_RULE);
    }

    @Test
    void explicit_lua_request_without_selection_allows_lua_context() {
        ProjectContext context = new ProjectContext(
                new CursorContext("script.lua", new Position(0, 0)), null, List.of(), List.of());

        assertThat(PromptRules.agentSystemRules("请用 Lua 实现", context.toPromptFragment(null)))
                .doesNotContain(PromptRules.JAVASCRIPT_ONLY_RULE);
    }
}
