package com.dimension.codeassistant.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.dimension.codeassistant.eval.EvalGate.GateResult;
import com.dimension.codeassistant.eval.EvalGate.GateVerdict;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Task 6：EvalGate 回归门禁判定单元测试（纯逻辑，无 Spring 上下文、无 Mock）。
 * <p>
 * 覆盖：低于基线 → FAIL；全部达标 → PASS；无样本 / 指标全缺失 / 未配置基线 → REPORT_ONLY
 * 且不伪造分数（缺失指标保持 null，不补 0.0）。
 */
class EvalGateTest {

    private EvalGate gate(Map<String, Double> baseline) {
        return new EvalGate(baseline);
    }

    private EvalRun run(int sampleCount, Double faithfulness, Double answerRelevancy,
                        Double contextPrecision, Double contextRecall,
                        Double factualCorrectness, Double semanticSimilarity) {
        return new EvalRun("run-x", EvalRun.STATUS_OK, sampleCount,
                new EvalMetrics(faithfulness, answerRelevancy, contextPrecision,
                        contextRecall, factualCorrectness, semanticSimilarity));
    }

    @Test
    void 任一指标低于基线返回FAIL并记录breach() {
        EvalGate g = gate(Map.of("faithfulness", 0.8, "context_recall", 0.7));

        GateResult r = g.evaluate(run(10, 0.7, 0.9, null, 0.6, null, null));

        assertThat(r.verdict()).isEqualTo(GateVerdict.FAIL);
        assertThat(r.breaches()).anyMatch(b -> b.contains("faithfulness"));
        assertThat(r.breaches()).anyMatch(b -> b.contains("context_recall"));
        // 等于基线不算"低于"，不 breach
        assertThat(r.breaches()).noneMatch(b -> b.contains("answer_relevancy"));
    }

    @Test
    void 全部达标返回PASS() {
        EvalGate g = gate(Map.of("faithfulness", 0.8, "context_recall", 0.7));

        GateResult r = g.evaluate(run(10, 0.85, 0.9, 0.8, 0.75, 0.7, 0.6));

        assertThat(r.verdict()).isEqualTo(GateVerdict.PASS);
        assertThat(r.breaches()).isEmpty();
    }

    @Test
    void 无样本返回REPORT_ONLY且不伪造分数() {
        EvalGate g = gate(Map.of("faithfulness", 0.8));
        EvalRun empty = run(0, null, null, null, null, null, null);

        GateResult r = g.evaluate(empty);

        assertThat(r.verdict()).isEqualTo(GateVerdict.REPORT_ONLY);
        // 诚实：缺失指标保持 null，绝不补 0.0 去判 FAIL
        assertThat(empty.metrics().faithfulness()).isNull();
        assertThat(empty.metrics().contextRecall()).isNull();
        assertThat(r.reason()).contains("样本");
    }

    @Test
    void 有样本但所有指标缺失返回REPORT_ONLY() {
        EvalGate g = gate(Map.of("faithfulness", 0.8));

        GateResult r = g.evaluate(run(5, null, null, null, null, null, null));

        assertThat(r.verdict()).isEqualTo(GateVerdict.REPORT_ONLY);
    }

    @Test
    void 有指标但未配置基线返回REPORT_ONLY不伪造PASS() {
        EvalGate g = gate(Map.of()); // 无任何基线配置

        GateResult r = g.evaluate(run(5, 0.5, 0.5, 0.5, 0.5, 0.5, 0.5));

        assertThat(r.verdict()).isEqualTo(GateVerdict.REPORT_ONLY);
    }
}
