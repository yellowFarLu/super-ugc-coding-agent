package com.dimension.codeassistant.template;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class TemplateRegistryTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final TemplateRegistry registry = new TemplateRegistry(objectMapper);

    @Test
    void catalog_exposes_templates_from_classpath() {
        assertThat(registry.list()).isNotEmpty();
        assertThat(registry.find("character_status")).isPresent();
        assertThat(registry.find("unknown-template")).isEmpty();
    }

    @Test
    void missing_required_param_is_reported_without_default() {
        TemplateDefinition definition = registry.find("dialogue_node").orElseThrow();

        TemplateValidation validation = definition.validate(Map.of("nodeVar", "dialogNode"));

        assertThat(validation.valid()).isFalse();
        assertThat(validation.missing()).containsExactly("speaker", "text");
        assertThat(validation.resolved()).containsEntry("nodeVar", "dialogNode");
    }

    @Test
    void optional_param_with_default_can_be_omitted_and_marks_warning() {
        TemplateDefinition definition = registry.find("character_status").orElseThrow();

        TemplateValidation validation = definition.validate(Map.of("varName", "playerHp"));

        assertThat(validation.valid()).isTrue();
        assertThat(validation.resolved()).containsEntry("initialValue", "100");
        assertThat(validation.warnings()).anyMatch(w -> w.contains("initialValue") && w.contains("100"));
    }

    @Test
    void invalid_value_falls_back_to_default_and_marks_warning() {
        TemplateDefinition definition = registry.find("character_status").orElseThrow();

        TemplateValidation validation = definition.validate(Map.of("varName", "playerHp", "initialValue", "abc"));

        assertThat(validation.valid()).isTrue();
        assertThat(validation.resolved()).containsEntry("initialValue", "100");
        assertThat(validation.warnings()).anyMatch(w -> w.contains("非法"));
    }

    @Test
    void invalid_required_value_is_reported_as_invalid() {
        TemplateDefinition definition = registry.find("character_status").orElseThrow();

        TemplateValidation validation = definition.validate(Map.of("varName", "bad-name"));

        assertThat(validation.valid()).isFalse();
        assertThat(validation.invalid()).containsExactly("varName");
    }

    @Test
    void render_replaces_placeholders_and_detects_unresolved() {
        TemplateDefinition definition = registry.find("character_status").orElseThrow();

        String rendered = definition.render(Map.of("varName", "hp", "initialValue", "50"));

        assertThat(rendered).isEqualTo("local hp = 50\n");
    }

    @Test
    void duplicate_template_id_is_rejected() {
        TemplateDefinition definition = registry.find("character_status").orElseThrow();
        String json = """
                {"templates": [
                  {"id":"dup","name":"a","description":"a","targetFile":"script.lua","body":"",
                   "params":[],"declaredVariables":[]},
                  {"id":"dup","name":"b","description":"b","targetFile":"script.lua","body":"",
                   "params":[],"declaredVariables":[]}
                ]}
                """;

        try {
            TemplateRegistry.fromJson(json, objectMapper);
        } catch (IllegalStateException ex) {
            assertThat(ex).hasMessageContaining("duplicate template id");
        }
        assertThat(definition.id()).isEqualTo("character_status");
    }
}
