package com.dimension.codeassistant.eval;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Task 6：定时回归评测门禁调度器。
 * <p>
 * 通过 {@link RagasRunClient} 读取 wiki-Agent 最近一次 RAGAS 运行，交 {@link EvalGate}
 * 判定并写日志供出口评审取证。任何上游异常都只 warn，不抛错、不影响 Agent 主链路。
 * <p>
 * 调度默认<b>禁用</b>：{@code assistant.eval.gate.cron=-} 时本 Bean 不创建（无 @Scheduled 注册）；
 * 运维显式配置真实 cron（如 {@code 0 0 2 * * *}）后才触发。基线阈值同样默认空 → REPORT_ONLY。
 */
@Component
@ConditionalOnExpression("!'${assistant.eval.gate.cron:-}'.trim().equals('-')")
public class EvalRegressionScheduler {

    private static final Logger log = LoggerFactory.getLogger(EvalRegressionScheduler.class);

    private final EvalGate evalGate;
    private final RagasRunClient ragasRunClient;

    public EvalRegressionScheduler(EvalGate evalGate, RagasRunClient ragasRunClient) {
        this.evalGate = evalGate;
        this.ragasRunClient = ragasRunClient;
    }

    @Scheduled(cron = "${assistant.eval.gate.cron}")
    public EvalGate.GateResult runRegression() {
        RagasRunClient.LatestRun latest = ragasRunClient.latest();
        if (latest.run() == null) {
            log.info("eval gate: {}，REPORT_ONLY（不伪造分数）", latest.reason());
            return new EvalGate.GateResult(EvalGate.GateVerdict.REPORT_ONLY, List.of(), latest.reason());
        }
        EvalRun evalRun = latest.run();
        EvalGate.GateResult result = evalGate.evaluate(evalRun);
        log.info("eval gate runId={} status={} samples={} verdict={} breaches={} reason={}",
                evalRun.runId(), evalRun.status(), evalRun.sampleCount(),
                result.verdict(), result.breaches(), result.reason());
        return result;
    }
}
