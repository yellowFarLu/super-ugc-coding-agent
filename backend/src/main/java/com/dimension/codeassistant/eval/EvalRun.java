package com.dimension.codeassistant.eval;

/**
 * Task 6：一次评测运行的轻量只读视图，供 {@link EvalGate} 判定。
 * <p>
 * 字段来自 wiki-Agent RAGAS 运行详情（{@code GET /api/metrics/ragas/runs/{runId}} 的
 * {@code run} 节点）。{@code sampleCount} 为本次参与评分的样本数；{@code status} 取值与
 * {@code RagasEvalRunEntity.status} 一致（OK / ERROR / EMPTY）。
 */
public record EvalRun(String runId, String status, int sampleCount, EvalMetrics metrics) {

    public static final String STATUS_OK = "OK";
    public static final String STATUS_ERROR = "ERROR";
    public static final String STATUS_EMPTY = "EMPTY";
}
