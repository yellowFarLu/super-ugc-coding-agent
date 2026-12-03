package com.dimension.codeassistant.memory.history;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class HistoricalEventExtractionWorker {

    private final HistoricalEventExtractionService extractionService;

    public HistoricalEventExtractionWorker(HistoricalEventExtractionService extractionService) {
        this.extractionService = extractionService;
    }

    @Scheduled(fixedDelayString = "${assistant.memory.history.extraction.poll-ms:1000}",
            initialDelayString = "${assistant.memory.history.extraction.poll-ms:1000}")
    public void processDueJobs() {
        extractionService.processDueJobs();
    }
}
