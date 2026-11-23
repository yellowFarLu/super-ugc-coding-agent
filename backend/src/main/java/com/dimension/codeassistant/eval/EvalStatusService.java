package com.dimension.codeassistant.eval;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

/**
 * 评测状态只读视图：真实读取最近一次 RAGAS 运行并复用 EvalGate 裁决，
 * 无配置/不可达/无记录时如实 REPORT_ONLY，指标保持 null。
 */
@Service
public class EvalStatusService {

    private final RagasRunClient ragasRunClient;
    private final EvalGate evalGate;
    private final EvalCaseRepository evalCaseRepository;

    public EvalStatusService(RagasRunClient ragasRunClient, EvalGate evalGate,
                             EvalCaseRepository evalCaseRepository) {
        this.ragasRunClient = ragasRunClient;
        this.evalGate = evalGate;
        this.evalCaseRepository = evalCaseRepository;
    }

    public EvalStatus status() {
        RagasRunClient.LatestRun latest = ragasRunClient.latest();
        EvalRun run = latest.run();
        EvalGate.GateResult gateResult = run == null
                ? new EvalGate.GateResult(EvalGate.GateVerdict.REPORT_ONLY, List.of(), latest.reason())
                : evalGate.evaluate(run);
        return new EvalStatus(
                ragasRunClient.configured(),
                run == null,
                run == null ? null : run.runId(),
                run == null ? null : run.status(),
                run == null ? null : run.sampleCount(),
                run == null ? null : run.metrics(),
                evalGate.baseline(),
                gateResult.verdict().name(),
                gateResult.breaches(),
                gateResult.reason(),
                evalCaseRepository.count(),
                Instant.now());
    }

    public record EvalStatus(
            boolean configured,
            boolean degraded,
            String runId,
            String status,
            Integer sampleCount,
            EvalMetrics metrics,
            Map<String, Double> baseline,
            String verdict,
            List<String> breaches,
            String reason,
            long caseCount,
            Instant checkedAt) {
    }
}
