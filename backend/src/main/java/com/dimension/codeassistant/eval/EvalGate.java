package com.dimension.codeassistant.eval;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Task 6：回归门禁判定器（纯逻辑，无 Spring / 无网络，可直接单测）。
 * <p>
 * 判定规则（诚实口径，不伪造分数）：
 * <ol>
 *   <li>无样本（sampleCount≤0）或指标全缺失 → {@code REPORT_ONLY}，缺失指标保持 null；</li>
 *   <li>存在指标但没有任何一项配置了基线 → {@code REPORT_ONLY}（不伪造 PASS）；</li>
 *   <li>对每项"有真实值且配置了基线"的指标：{@code value < baseline} 记为 breach；</li>
 *   <li>有 breach → {@code FAIL}；否则 → {@code PASS}。</li>
 * </ol>
 * 等于基线不算"低于"，不 breach。基线由 {@code assistant.eval.gate.baseline.*} 配置注入。
 */
public class EvalGate {

    public enum GateVerdict {
        PASS, FAIL, REPORT_ONLY
    }

    public record GateResult(GateVerdict verdict, List<String> breaches, String reason) {
    }

    private final Map<String, Double> baseline;

    public EvalGate(Map<String, Double> baseline) {
        this.baseline = baseline == null ? Map.of() : Map.copyOf(baseline);
    }

    public GateResult evaluate(EvalRun run) {
        if (run == null || run.sampleCount() <= 0
                || run.metrics() == null || !run.metrics().hasAny()) {
            return new GateResult(GateVerdict.REPORT_ONLY, List.of(),
                    "无可判定样本或指标缺失，仅 REPORT_ONLY，不伪造分数");
        }
        List<String> breaches = new ArrayList<>();
        boolean anyGated = false;
        for (String key : EvalMetrics.KEYS) {
            Double value = run.metrics().value(key);
            Double threshold = baseline.get(key);
            if (value != null && threshold != null) {
                anyGated = true;
                if (value < threshold) {
                    breaches.add(key + "=" + value + " < baseline " + threshold);
                }
            }
        }
        if (!anyGated) {
            return new GateResult(GateVerdict.REPORT_ONLY, List.of(),
                    "存在指标但未配置基线，不伪造 PASS，仅 REPORT_ONLY");
        }
        if (!breaches.isEmpty()) {
            return new GateResult(GateVerdict.FAIL, List.copyOf(breaches),
                    "存在低于基线的指标");
        }
        return new GateResult(GateVerdict.PASS, List.of(), "全部已配置基线的指标达标");
    }

    public Map<String, Double> baseline() {
        return baseline;
    }
}
