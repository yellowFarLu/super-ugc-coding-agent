package com.dimension.codeassistant.runtime;

import java.util.List;

import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.SymbolType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LuaRuntimeServiceTest {

    private final LuaRuntimeService service = new LuaRuntimeService();

    @Test
    void prints_to_captured_stdout() {
        LuaRunResult result = service.run("print('hello lua')", List.of(), null);

        assertThat(result.ok()).isTrue();
        assertThat(result.stdout()).isEqualTo("hello lua\n");
        assertThat(result.error()).isNull();
    }

    @Test
    void reports_syntax_error_with_line() {
        LuaRunResult result = service.run("local x =\nfunction f(", List.of(), null);

        assertThat(result.ok()).isFalse();
        assertThat(result.error().kind()).isEqualTo("syntax");
        assertThat(result.error().message()).isNotBlank();
    }

    @Test
    void reports_runtime_error_with_line() {
        LuaRunResult result = service.run("local a = 1\nlocal b = nil + 1\nprint(b)", List.of(), null);

        assertThat(result.ok()).isFalse();
        assertThat(result.error().kind()).isEqualTo("runtime");
        assertThat(result.error().line()).isEqualTo(2);
    }

    @Test
    void project_functions_are_injected_as_noop_stubs() {
        List<ProjectSymbol> symbols = List.of(new ProjectSymbol("ShowUI", SymbolType.FUNCTION, "显示UI界面"));

        LuaRunResult result = service.run("ShowUI()\nprint('after')", symbols, null);

        assertThat(result.ok()).isTrue();
        assertThat(result.stdout()).isEqualTo("after\n");
        assertThat(result.stubbedSymbols()).containsExactly("ShowUI(function)");
    }

    @Test
    void project_variables_are_injected_with_typed_default() {
        List<ProjectSymbol> symbols = List.of(
                new ProjectSymbol("hp", SymbolType.VARIABLE, "number"),
                new ProjectSymbol("playerName", SymbolType.VARIABLE, "string"),
                new ProjectSymbol("bag", SymbolType.VARIABLE, "table"));

        LuaRunResult result = service.run(
                "hp = hp + 10\nprint(hp)\nprint(playerName == '')\nprint(type(bag))", symbols, null);

        assertThat(result.ok()).isTrue();
        assertThat(result.stdout()).isEqualTo("10\ntrue\ntable\n");
        assertThat(result.stubbedSymbols()).hasSize(3);
    }

    @Test
    void undeclared_function_call_is_a_real_runtime_error() {
        LuaRunResult result = service.run("NoSuchFunction()", List.of(
                new ProjectSymbol("ShowUI", SymbolType.FUNCTION, "")), null);

        assertThat(result.ok()).isFalse();
        assertThat(result.error().kind()).isEqualTo("runtime");
        assertThat(result.error().line()).isEqualTo(1);
        assertThat(result.error().message()).contains("attempt to call");
    }

    @Test
    void infinite_loop_is_stopped_by_timeout() {
        LuaRunResult result = service.run("while true do end", List.of(), 300);

        assertThat(result.ok()).isFalse();
        assertThat(result.timedOut()).isTrue();
        assertThat(result.error().kind()).isEqualTo("timeout");
    }
}
