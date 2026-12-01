package com.dimension.codeassistant.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.SymbolType;
import org.junit.jupiter.api.Test;

class ScopeFilterTest {

    private final List<ProjectSymbol> all = List.of(
            new ProjectSymbol("hp", SymbolType.VARIABLE, ""),
            new ProjectSymbol("ShowUI", SymbolType.FUNCTION, ""),
            new ProjectSymbol("mainPanel", SymbolType.UI, ""),
            new ProjectSymbol("bg.png", SymbolType.ASSET, ""));

    private List<String> namesOf(String scope) {
        return ProjectContextService.filterByScope(all, scope).stream()
                .map(ProjectSymbol::name)
                .toList();
    }

    @Test
    void null_or_blank_scope_keeps_all() {
        assertThat(namesOf(null)).containsExactlyInAnyOrder("hp", "ShowUI", "mainPanel", "bg.png");
        assertThat(namesOf("")).containsExactlyInAnyOrder("hp", "ShowUI", "mainPanel", "bg.png");
        assertThat(namesOf("  ")).containsExactlyInAnyOrder("hp", "ShowUI", "mainPanel", "bg.png");
    }

    @Test
    void function_scope_only_functions() {
        assertThat(namesOf("函数")).containsExactly("ShowUI");
    }

    @Test
    void ui_scope_includes_ui_and_assets() {
        assertThat(namesOf("UI界面")).containsExactlyInAnyOrder("mainPanel", "bg.png");
    }

    @Test
    void story_scope_includes_variables_and_functions() {
        assertThat(namesOf("剧情")).containsExactlyInAnyOrder("hp", "ShowUI");
    }

    @Test
    void unknown_scope_keeps_all() {
        assertThat(namesOf("其它")).containsExactlyInAnyOrder("hp", "ShowUI", "mainPanel", "bg.png");
    }
}
