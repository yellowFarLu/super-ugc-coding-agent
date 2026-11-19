package com.dimension.codeassistant.observability;

/**
 * 过程指标基线。窗口内无合格样本时字段为 "missing"，不输出 0 冒充结果。
 */
public record BaselineMetrics(
        String onePassRate,
        String adoptionRate,
        String reworkRate,
        String sessionCompletionRate,
        String templateAssemblySuccessRate,
        long modelSampleTurns,
        long codeSampleTurns,
        long askSampleSessions,
        long templateSampleCalls) {
}
