package com.dimension.codeassistant.eval;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Task 6：回归门禁配置。
 * <p>
 * {@code baseline} 为六项 RAGAS 指标的门禁阈值（key 与 {@link EvalMetrics#KEYS} 一致）。
 * <b>默认空</b>——在拿到首轮夜跑真实分数前不得伪造阈值；未配置基线时门禁一律
 * {@code REPORT_ONLY}，不会放行也不会误杀。
 * {@code cron} 默认 "-"（禁用），由运维显式配置后才触发定时回归（如
 * {@code assistant.eval.gate.cron=0 0 2 * * *}）。
 */
@ConfigurationProperties(prefix = "assistant.eval.gate")
public class EvalGateProperties {

    private Map<String, Double> baseline = new LinkedHashMap<>();

    /** 默认禁用："-" 表示不调度。 */
    private String cron = "-";

    public Map<String, Double> getBaseline() {
        return baseline;
    }

    public void setBaseline(Map<String, Double> baseline) {
        this.baseline = baseline == null ? new LinkedHashMap<>() : baseline;
    }

    public String getCron() {
        return cron;
    }

    public void setCron(String cron) {
        this.cron = cron;
    }
}
