package com.dimension.codeassistant.runtime;

import java.util.List;

import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.SymbolType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JsRuntimeServiceTest {

    private final JsRuntimeService service = new JsRuntimeService();

    {
        service.warmUp(); // 单测不经过 Spring 容器，手动触发引擎预热
    }

    @Test
    void user_reported_js_function_executes_and_prints() {
        LuaRunResult result = service.run(
                "function ShowUI() {\n  console.log(\"你好\")\n}\nShowUI();", List.of(), null);

        assertThat(result.ok()).isTrue();
        assertThat(result.stdout()).isEqualTo("你好\n");
        assertThat(result.error()).isNull();
    }

    @Test
    void console_levels_are_all_captured() {
        LuaRunResult result = service.run(
                "console.log('a', 1);\nconsole.info('b');\nconsole.warn('c');\nconsole.error('d');", List.of(), null);

        assertThat(result.ok()).isTrue();
        assertThat(result.stdout()).isEqualTo("a 1\nb\nc\nd\n");
    }

    @Test
    void reports_syntax_error_with_line() {
        LuaRunResult result = service.run("const ok = 1;\nconst x = ;", List.of(), null);

        assertThat(result.ok()).isFalse();
        assertThat(result.error().kind()).isEqualTo("syntax");
        assertThat(result.error().line()).isEqualTo(2);
        assertThat(result.error().message()).isNotBlank();
    }

    @Test
    void reports_runtime_error_with_line() {
        LuaRunResult result = service.run("const a = 1;\nnull.foo();", List.of(), null);

        assertThat(result.ok()).isFalse();
        assertThat(result.error().kind()).isEqualTo("runtime");
        assertThat(result.error().line()).isEqualTo(2);
        assertThat(result.error().message()).contains("TypeError");
    }

    @Test
    void project_functions_are_injected_as_noop_stubs() {
        List<ProjectSymbol> symbols = List.of(new ProjectSymbol("ShowUI", SymbolType.FUNCTION, "显示UI界面"));

        LuaRunResult result = service.run("ShowUI();\nconsole.log('after');", symbols, null);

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
                "hp = hp + 10;\nconsole.log(hp);\nconsole.log(playerName === '');\nconsole.log(typeof bag);",
                symbols, null);

        assertThat(result.ok()).isTrue();
        assertThat(result.stdout()).isEqualTo("10\ntrue\nobject\n");
        assertThat(result.stubbedSymbols()).hasSize(3);
    }

    @Test
    void undeclared_function_call_is_a_real_runtime_error() {
        LuaRunResult result = service.run("NoSuchFunction();", List.of(
                new ProjectSymbol("ShowUI", SymbolType.FUNCTION, "")), null);

        assertThat(result.ok()).isFalse();
        assertThat(result.error().kind()).isEqualTo("runtime");
        assertThat(result.error().line()).isEqualTo(1);
        assertThat(result.error().message()).contains("NoSuchFunction");
    }

    @Test
    void infinite_loop_is_stopped_by_timeout() {
        LuaRunResult result = service.run("while (true) {}", List.of(), 300);

        assertThat(result.ok()).isFalse();
        assertThat(result.timedOut()).isTrue();
        assertThat(result.error().kind()).isEqualTo("timeout");
    }

    @Test
    void host_access_is_denied() {
        LuaRunResult result = service.run("Java.type('java.lang.System').exit(0);", List.of(), null);

        assertThat(result.ok()).isFalse();
        assertThat(result.error().kind()).isEqualTo("runtime");
    }

    @Test
    void stdout_before_error_is_preserved() {
        LuaRunResult result = service.run("console.log('before');\nnull.foo();", List.of(), null);

        assertThat(result.ok()).isFalse();
        assertThat(result.stdout()).isEqualTo("before\n");
    }
}
