package com.dimension.codeassistant.apply;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.dimension.codeassistant.apply.model.CodePatch;
import com.dimension.codeassistant.context.ProjectContext;
import com.dimension.codeassistant.context.model.CursorContext;
import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.Selection;
import com.dimension.codeassistant.context.model.SymbolType;
import com.dimension.codeassistant.context.model.VariableSpec;
import org.junit.jupiter.api.Test;

class ConflictDetectorTest {

    private final ConflictDetector detector = new ConflictDetector();

    private final ProjectContext context = new ProjectContext(
            new CursorContext("script.lua", new Position(0, 0)),
            new Selection(new Position(0, 0), new Position(0, 0), ""),
            List.of(new ProjectSymbol("hp", SymbolType.VARIABLE, "number")),
            List.of());

    @Test
    void duplicate_variable_is_detected() {
        CodePatch patch = patch("script.lua", List.of(new VariableSpec("hp", "number", "1")), List.of());

        ConflictReport report = detector.detect(patch, context);

        assertThat(report.blocked()).isTrue();
        assertThat(report.conflicts()).anyMatch(c -> c.type() == ConflictType.DUPLICATE_VARIABLE);
    }

    @Test
    void cross_file_patch_is_scope_violation() {
        CodePatch patch = patch("other.lua", List.of(), List.of());

        ConflictReport report = detector.detect(patch, context);

        assertThat(report.conflicts()).anyMatch(c -> c.type() == ConflictType.SCOPE_VIOLATION);
    }

    @Test
    void unresolved_symbol_is_detected() {
        CodePatch patch = patch("script.lua", List.of(), List.of("PlayMusic"));

        ConflictReport report = detector.detect(patch, context);

        assertThat(report.conflicts()).anyMatch(c -> c.type() == ConflictType.UNRESOLVED_SYMBOL);
    }

    @Test
    void selection_drift_is_scope_violation() {
        ProjectContext drifted = new ProjectContext(
                new CursorContext("script.lua", new Position(0, 0)),
                new Selection(new Position(0, 0), new Position(0, 5), "other"),
                List.of(),
                List.of());
        CodePatch patch = new CodePatch("script.lua", new Position(0, 0), new Position(0, 5),
                "local", "local x = 1", List.of(), List.of());

        ConflictReport report = detector.detect(patch, drifted);

        assertThat(report.conflicts()).anyMatch(c -> c.type() == ConflictType.SCOPE_VIOLATION);
    }

    @Test
    void insertion_patch_ignores_stale_selection() {
        ProjectContext withSelection = new ProjectContext(
                new CursorContext("script.lua", new Position(0, 0)),
                new Selection(new Position(0, 0), new Position(0, 5), "other"),
                List.of(),
                List.of());
        // oldCode 为空的纯插入（如模板装配）不应受编辑器残留选区影响
        CodePatch patch = patch("script.lua", List.of(), List.of());

        assertThat(detector.detect(patch, withSelection).blocked()).isFalse();
    }

    @Test
    void clean_patch_is_not_blocked() {
        CodePatch patch = patch("script.lua", List.of(new VariableSpec("atk", "number", "1")), List.of("hp"));

        assertThat(detector.detect(patch, context).blocked()).isFalse();
    }

    @Test
    void differ_shows_changed_lines() {
        String diff = PatchDiffer.diff("local a = 1\nlocal b = 2\n", "local a = 1\nlocal b = 3\n");

        assertThat(diff).contains("-local b = 2").contains("+local b = 3").contains(" local a = 1");
    }

    private CodePatch patch(String file, List<VariableSpec> variables, List<String> references) {
        return new CodePatch(file, new Position(0, 0), new Position(0, 0), "", "local x = 1",
                variables, references);
    }
}
