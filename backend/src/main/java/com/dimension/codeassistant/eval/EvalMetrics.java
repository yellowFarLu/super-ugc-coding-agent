package com.dimension.codeassistant.eval;

import java.util.List;

/**
 * Task 6：一次评测运行的六项 RAGAS 指标（与 wiki-Agent {@code RagasEvalRunEntity} 对齐）。
 * <p>
 * 字段为 {@code Double}：{@code null} 表示该指标本次未产出/缺失。门禁判定时
 * 缺失指标保持 null，绝不补 0.0 去"伪造"低分判 FAIL（诚实口径）。
 * 指标键名（与基线配置、wiki-Agent JSON 对齐）：
 * faithfulness / answer_relevancy / context_precision / context_recall /
 * factual_correctness / semantic_similarity。
 */
public record EvalMetrics(
        Double faithfulness,
        Double answerRelevancy,
        Double contextPrecision,
        Double contextRecall,
        Double factualCorrectness,
        Double semanticSimilarity) {

    public static final List<String> KEYS = List.of(
            "faithfulness", "answer_relevancy", "context_precision",
            "context_recall", "factual_correctness", "semantic_similarity");

    public Double value(String key) {
        if (key == null) {
            return null;
        }
        return switch (key) {
            case "faithfulness" -> faithfulness;
            case "answer_relevancy" -> answerRelevancy;
            case "context_precision" -> contextPrecision;
            case "context_recall" -> contextRecall;
            case "factual_correctness" -> factualCorrectness;
            case "semantic_similarity" -> semanticSimilarity;
            default -> null;
        };
    }

    public boolean hasAny() {
        return faithfulness != null || answerRelevancy != null || contextPrecision != null
                || contextRecall != null || factualCorrectness != null || semanticSimilarity != null;
    }
}
