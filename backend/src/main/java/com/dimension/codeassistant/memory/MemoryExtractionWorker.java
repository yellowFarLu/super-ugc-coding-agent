package com.dimension.codeassistant.memory;

import java.time.Instant;
import java.util.Optional;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class MemoryExtractionWorker {

    private static final int MAX_JOBS_PER_RUN = 20;

    private final MemoryExtractionJobRepository jobRepository;
    private final MemoryExtractionService extractionService;

    public MemoryExtractionWorker(MemoryExtractionJobRepository jobRepository,
                                  MemoryExtractionService extractionService) {
        this.jobRepository = jobRepository;
        this.extractionService = extractionService;
    }

    @Scheduled(fixedDelayString = "${assistant.memory.extraction.poll-ms:1000}",
            initialDelayString = "${assistant.memory.extraction.poll-ms:1000}")
    public void processDueJobs() {
        jobRepository.recoverStale(Instant.now().minusSeconds(60));
        for (int i = 0; i < MAX_JOBS_PER_RUN; i++) {
            Optional<MemoryExtractionJob> claimed = jobRepository.claimNext(Instant.now());
            if (claimed.isEmpty()) {
                return;
            }
            extractionService.process(claimed.get());
        }
    }
}
