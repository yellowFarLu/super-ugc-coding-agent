package com.dimension.codeassistant.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.dimension.codeassistant.memory.history.HistoricalEventExtractionService;
import com.dimension.codeassistant.memory.history.HistoricalEventExtractionWorker;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;

class MemoryExtractionSchedulingIsolationTest {

    @Test
    void scheduled_registration_is_canceled_while_manual_worker_remains_real() {
        MemoryExtractionJobRepository repository = mock(MemoryExtractionJobRepository.class);
        MemoryExtractionService extractionService = mock(MemoryExtractionService.class);
        HistoricalEventExtractionService historicalService = mock(HistoricalEventExtractionService.class);

        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            new MemoryExtractionSchedulingTestInitializer().initialize(context);
            context.register(SchedulingConfiguration.class);
            context.registerBean(MemoryExtractionJobRepository.class, () -> repository);
            context.registerBean(MemoryExtractionService.class, () -> extractionService);
            context.registerBean(MemoryExtractionWorker.class,
                    () -> new MemoryExtractionWorker(repository, extractionService));
            context.registerBean(HistoricalEventExtractionWorker.class,
                    () -> new HistoricalEventExtractionWorker(historicalService));
            context.refresh();

            ScheduledAnnotationBeanPostProcessor scheduledProcessor = context.getBean(
                    "org.springframework.context.annotation.internalScheduledAnnotationProcessor",
                    ScheduledAnnotationBeanPostProcessor.class);
            assertThat(scheduledProcessor.getScheduledTasks()).isEmpty();

            MemoryExtractionWorker worker = context.getBean(MemoryExtractionWorker.class);
            worker.processDueJobs();
            verify(repository).recoverStale(any());
            context.getBean(HistoricalEventExtractionWorker.class).processDueJobs();
            verify(historicalService).processDueJobs();
        }
    }

    @Configuration
    @EnableScheduling
    static class SchedulingConfiguration {
    }
}
