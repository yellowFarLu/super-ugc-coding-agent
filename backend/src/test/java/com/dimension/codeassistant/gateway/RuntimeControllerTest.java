package com.dimension.codeassistant.gateway;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RuntimeControllerTest {

    @Test
    void user_reported_js_snippet_is_detected_as_js() {
        assertThat(RuntimeController.resolveLanguage(null,
                "function ShowUI() {\n  console.log(\"你好\")\n}")).isEqualTo("js");
    }

    @Test
    void lua_snippet_is_detected_as_lua() {
        assertThat(RuntimeController.resolveLanguage(null,
                "local hp = 10\nfunction dealDamage(amount)\n  hp = hp - amount\n  print(hp)\nend\n"))
                .isEqualTo("lua");
    }

    @Test
    void arrow_function_and_let_are_js_hints() {
        assertThat(RuntimeController.resolveLanguage(null, "const add = (a, b) => a + b;")).isEqualTo("js");
        assertThat(RuntimeController.resolveLanguage(null, "let x = 1;")).isEqualTo("js");
    }

    @Test
    void explicit_language_wins_over_detection() {
        assertThat(RuntimeController.resolveLanguage("lua", "console.log('x')")).isEqualTo("lua");
        assertThat(RuntimeController.resolveLanguage("JS", "print('x')")).isEqualTo("js");
    }

    @Test
    void unsupported_language_is_rejected() {
        assertThatThrownBy(() -> RuntimeController.resolveLanguage("python", "print(1)"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unsupported language");
    }
}
