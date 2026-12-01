package com.dimension.codeassistant.memory.historical;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 历史事件提炼轮询 worker（设计稿 4.4.5 写侧）。定时驱动 {@link HistoricalEventExtractionService#processDueJobs()}。
 * 单轮异常不影响后续轮次。
 */
@Component
public class HistoricalExtractionWorker {

    private static final Logger log = LoggerFactory.getLogger(HistoricalExtractionWorker.class);

    private final HistoricalEventExtractionService extractionService;

    public HistoricalExtractionWorker(HistoricalEventExtractionService extractionService) {
        this.extractionService = extractionService;
    }

    @Scheduled(fixedDelayString = "${assistant.memory.historical.extraction-poll-ms:30000}",
            initialDelayString = "${assistant.memory.historical.extraction-initial-delay-ms:15000}")
    public void processDueJobs() {
        try {
            int processed = extractionService.processDueJobs();
            if (processed > 0) {
                log.debug("historical event extraction processed {} job(s)", processed);
            }
        } catch (Exception ex) {
            log.warn("historical extraction worker run failed: {}", ex.getMessage());
        }
    }
}
