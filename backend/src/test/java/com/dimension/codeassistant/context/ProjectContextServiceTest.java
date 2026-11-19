package com.dimension.codeassistant.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.dimension.codeassistant.context.model.CursorContext;
import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.Selection;
import com.dimension.codeassistant.context.model.SymbolType;
import org.junit.jupiter.api.Test;

class ProjectContextServiceTest {

    @Test
    void known_symbols_and_local_declarations_are_not_unresolved() {
        Selection selection = new Selection(new Position(0, 0), new Position(0, 44),
                "local newHp = hp + 1\nShowUI('bag')\nGetItemCount()");
        List<ProjectSymbol> symbols = List.of(
                new ProjectSymbol("hp", SymbolType.VARIABLE, "number"),
                new ProjectSymbol("ShowUI", SymbolType.FUNCTION, ""));

        ProjectContext context = ProjectContextService.assemble(
                new CursorContext("script.lua", new Position(0, 10)), selection, symbols);

        assertThat(context.unresolvedSymbols()).containsExactly("GetItemCount");
    }

    @Test
    void all_references_resolved_when_symbols_exist() {
        Selection selection = new Selection(new Position(0, 0), new Position(0, 18), "local x = hp + atk");
        List<ProjectSymbol> symbols = List.of(
                new ProjectSymbol("hp", SymbolType.VARIABLE, "number"),
                new ProjectSymbol("atk", SymbolType.VARIABLE, "number"));

        ProjectContext context = ProjectContextService.assemble(
                new CursorContext("script.lua", new Position(0, 0)), selection, symbols);

        assertThat(context.unresolvedSymbols()).isEmpty();
        assertThat(context.symbols()).hasSize(2);
        assertThat(context.cursor().position()).isEqualTo(new Position(0, 0));
    }
}
