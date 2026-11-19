package com.dimension.codeassistant.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.observability.BaselineMetrics;
import com.dimension.codeassistant.observability.MetricsCalculator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class AssistantEvalSuiteTest {

    private final AssistantEvalSuite suite = new AssistantEvalSuite(new ObjectMapper());

    @Test
    void every_group_has_cases() {
        Map<String, List<EvalCase>> groups = suite.groups();

        assertThat(groups.keySet()).containsExactlyElementsOf(AssistantEvalSuite.GROUPS);
        assertThat(groups.values()).allSatisfy(cases -> assertThat(cases).isNotEmpty());
    }

    @Test
    void all_cases_are_valid_and_grouped() {
        List<EvalCase> cases = suite.cases();

        assertThat(cases).hasSizeGreaterThanOrEqualTo(AssistantEvalSuite.GROUPS.size());
        assertThat(cases).allSatisfy(evalCase -> {
            assertThat(evalCase.input()).isNotBlank();
            assertThat(evalCase.expected()).isNotBlank();
            assertThat(AssistantEvalSuite.GROUPS).contains(evalCase.category());
        });
    }

    @Test
    void metrics_without_samples_return_missing() {
        BaselineMetrics metrics = suite.metrics(List.of());

        assertThat(metrics.onePassRate()).isEqualTo(MetricsCalculator.MISSING);
        assertThat(metrics.adoptionRate()).isEqualTo(MetricsCalculator.MISSING);
        assertThat(metrics.reworkRate()).isEqualTo(MetricsCalculator.MISSING);
        assertThat(metrics.sessionCompletionRate()).isEqualTo(MetricsCalculator.MISSING);
        assertThat(metrics.templateAssemblySuccessRate()).isEqualTo(MetricsCalculator.MISSING);
    }
}
