package com.dimension.codeassistant.observability;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 基线指标计算（业界口径）：
 * - 一次通过率：模型输出成功的轮次中，未出现 RETRY 的占比；
 * - 采纳率：产出代码块的轮次中，出现 ADOPT 的占比；
 * - 返修率：产出代码块的轮次中，出现 RETRY 的占比；
 * - 会话完成率：发起过 ASK 的会话中，出现 ADOPT 的占比；
 * - 模板装配成功率：assemble_template 工具调用中 result=OK 的占比。
 * 分母为 0 时返回 "missing"。
 */
public final class MetricsCalculator {

    public static final String MISSING = "missing";

    private MetricsCalculator() {
    }

    public static BaselineMetrics calculate(List<TraceEvent> events) {
        Map<String, Set<String>> stagesByTurn = new HashMap<>();
        Set<String> modelTurns = new HashSet<>();
        Set<String> codeTurns = new HashSet<>();
        Set<String> askSessions = new HashSet<>();
        Set<String> adoptSessions = new HashSet<>();
        long templateCalls = 0;
        long templateSuccess = 0;

        for (TraceEvent event : events) {
            stagesByTurn.computeIfAbsent(event.turnId(), key -> new HashSet<>()).add(event.stage());
            switch (event.stage()) {
                case "MODEL_OUTPUT" -> modelTurns.add(event.turnId());
                case "CODE_BLOCK" -> codeTurns.add(event.turnId());
                case "ASK" -> askSessions.add(event.sessionId());
                case "ADOPT" -> adoptSessions.add(event.sessionId());
                case "TOOL_CALL" -> {
                    if ("assemble_template".equals(event.method())) {
                        templateCalls++;
                        if ("OK".equals(event.result())) {
                            templateSuccess++;
                        }
                    }
                }
                default -> {
                    // 其余阶段不参与当前基线口径
                }
            }
        }

        long firstPassTurns = 0;
        for (String turn : modelTurns) {
            Set<String> stages = stagesByTurn.getOrDefault(turn, Set.of());
            if (!stages.contains("RETRY")) {
                firstPassTurns++;
            }
        }
        long adoptTurns = codeTurns.stream().filter(turn -> stagesByTurn.getOrDefault(turn, Set.of()).contains("ADOPT")).count();
        long reworkTurns = codeTurns.stream().filter(turn -> stagesByTurn.getOrDefault(turn, Set.of()).contains("RETRY")).count();
        long completedSessions = askSessions.stream().filter(adoptSessions::contains).count();

        return new BaselineMetrics(
                ratio(firstPassTurns, modelTurns.size()),
                ratio(adoptTurns, codeTurns.size()),
                ratio(reworkTurns, codeTurns.size()),
                ratio(completedSessions, askSessions.size()),
                ratio(templateSuccess, templateCalls),
                modelTurns.size(),
                codeTurns.size(),
                askSessions.size(),
                templateCalls);
    }

    private static String ratio(long numerator, long denominator) {
        if (denominator == 0) {
            return MISSING;
        }
        return String.format(Locale.ROOT, "%.4f", numerator / (double) denominator);
    }
}
