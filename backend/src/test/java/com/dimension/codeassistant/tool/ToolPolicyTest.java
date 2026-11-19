package com.dimension.codeassistant.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ToolPolicyTest {

    private final ToolPolicy policy = new ToolPolicy();

    @Test
    void deny_wins_over_allow() {
        ToolDefinition tool = ToolDefinition.of("apply_patch", ToolPermission.WRITE)
                .allowFor("u1")
                .denyFor("u1");

        ToolDecision decision = policy.decide("u1", tool);

        assertThat(decision.decision()).isEqualTo(ToolDecision.Decision.DENY);
    }

    @Test
    void write_defaults_to_ask() {
        assertThat(policy.decide("u1", ToolDefinition.of("apply_patch", ToolPermission.WRITE)).decision())
                .isEqualTo(ToolDecision.Decision.ASK);
    }

    @Test
    void read_defaults_to_allow() {
        assertThat(policy.decide("u1", ToolDefinition.of("read_context", ToolPermission.READ)).decision())
                .isEqualTo(ToolDecision.Decision.ALLOW);
    }

    @Test
    void danger_defaults_to_deny() {
        assertThat(policy.decide("u1", ToolDefinition.of("drop_project", ToolPermission.DANGER)).decision())
                .isEqualTo(ToolDecision.Decision.DENY);
    }

    @Test
    void explicit_allow_overrides_write_default() {
        ToolDefinition tool = ToolDefinition.of("apply_patch", ToolPermission.WRITE).allowFor("u2");
        assertThat(policy.decide("u2", tool).decision()).isEqualTo(ToolDecision.Decision.ALLOW);
    }

    @Test
    void registry_rejects_unknown_tool() {
        ToolRegistry registry = new ToolRegistry(policy);
        registry.register(ToolDefinition.of("read_context", ToolPermission.READ));

        assertThat(registry.decide("u1", "read_context").decision()).isEqualTo(ToolDecision.Decision.ALLOW);
        assertThatThrownBy(() -> registry.decide("u1", "unknown")).isInstanceOf(IllegalArgumentException.class);
    }
}
