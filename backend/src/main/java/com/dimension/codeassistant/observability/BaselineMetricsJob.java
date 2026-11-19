package com.dimension.codeassistant.observability;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 周期性计算并打印基线指标，供看板与出口评审取证。
 */
@Component
public class BaselineMetricsJob {

    private static final Logger log = LoggerFactory.getLogger(BaselineMetricsJob.class);

    private final EventRepository repository;

    public BaselineMetricsJob(EventRepository repository) {
        this.repository = repository;
    }

    @Scheduled(fixedDelayString = "${observability.metrics.refresh-ms:300000}")
    public void refresh() {
        BaselineMetrics metrics = MetricsCalculator.calculate(repository.findAll());
        log.info("baseline metrics: onePass={} adoption={} rework={} completion={} template={} samples={}/{}/{}/{}",
                metrics.onePassRate(), metrics.adoptionRate(), metrics.reworkRate(),
                metrics.sessionCompletionRate(), metrics.templateAssemblySuccessRate(),
                metrics.modelSampleTurns(), metrics.codeSampleTurns(),
                metrics.askSampleSessions(), metrics.templateSampleCalls());
    }
}
