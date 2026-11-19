package com.dimension.codeassistant.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class MemoryPolicyTest {

    @Test
    void defaults_are_closed() {
        MemoryPolicy policy = new MemoryPolicy(false, false);

        assertThat(policy.crossSessionEnabled()).isFalse();
        assertThat(policy.crossProjectEnabled()).isFalse();
        assertThatThrownBy(policy::requireCrossSession).isInstanceOf(MemoryAccessDeniedException.class);
        assertThatThrownBy(policy::requireCrossProject).isInstanceOf(MemoryAccessDeniedException.class);
    }

    @Test
    void explicit_enable_allows_access() {
        MemoryPolicy policy = new MemoryPolicy(true, true);

        policy.requireCrossSession();
        policy.requireCrossProject();
    }
}
