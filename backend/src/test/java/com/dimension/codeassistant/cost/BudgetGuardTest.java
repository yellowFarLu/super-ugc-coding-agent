package com.dimension.codeassistant.cost;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class BudgetGuardTest {

    private final BudgetGuard guard = new BudgetGuard();
    private final ContextCompressor compressor = new ContextCompressor();

    @Test
    void within_budget_is_ok() {
        BudgetDecision decision = guard.enforce(new TaskBudget(1000, 10), new BudgetState(500, 3), true);

        assertThat(decision.action()).isEqualTo(BudgetDecision.Action.OK);
    }

    @Test
    void exceeding_tokens_requests_compression_before_stopping() {
        BudgetDecision decision = guard.enforce(new TaskBudget(1000, 10), new BudgetState(1200, 3), true);

        assertThat(decision.action()).isEqualTo(BudgetDecision.Action.COMPRESS);
        assertThat(decision.reason()).contains("token budget");
    }

    @Test
    void compression_already_applied_leads_to_stop() {
        BudgetDecision decision = guard.enforce(new TaskBudget(1000, 10), new BudgetState(1200, 3), false);

        assertThat(decision.shouldStop()).isTrue();
        assertThat(decision.reason()).contains("compression already applied");
    }

    @Test
    void iteration_limit_stops_with_explicit_reason() {
        BudgetDecision decision = guard.enforce(new TaskBudget(1000, 5), new BudgetState(10, 5), true);

        assertThat(decision.shouldStop()).isTrue();
        assertThat(decision.reason()).contains("iteration limit");
    }

    @Test
    void compression_drops_middle_history_and_keeps_recent() {
        List<String> segments = List.of("STATIC-SYSTEM-PROMPT", "old-1", "old-2", "old-3", "recent-1", "recent-2");

        CompressResult result = compressor.compress(segments, 8);

        assertThat(result.segments().get(0)).isEqualTo("STATIC-SYSTEM-PROMPT");
        assertThat(result.segments()).contains("recent-2");
        assertThat(result.dropped()).isGreaterThan(0);
        assertThat(result.estimatedTokens()).isLessThanOrEqualTo(8);
    }

    @Test
    void compression_keeps_last_segment_even_if_it_exceeds_budget() {
        CompressResult result = compressor.compress(List.of("STATIC", "x".repeat(400)), 10);

        assertThat(result.overBudget()).isTrue();
        assertThat(result.segments()).hasSize(2);
    }

    @Test
    void prompt_layout_puts_static_prefix_first() {
        List<String> layout = PromptLayout.staticPrefixFirst(List.of("rules"), List.of("user", "context"));

        assertThat(layout).containsExactly("rules", "user", "context");
    }
}
