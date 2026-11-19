package com.dimension.codeassistant.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class BaselineMetricsTest {

    @Autowired
    private EventPublisher publisher;

    @Autowired
    private AsyncEventWriter writer;

    @Autowired
    private EventRepository repository;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
    }

    @Test
    void returns_missing_when_no_samples() {
        BaselineMetrics metrics = MetricsCalculator.calculate(repository.findAll());

        assertThat(metrics.onePassRate()).isEqualTo("missing");
        assertThat(metrics.adoptionRate()).isEqualTo("missing");
        assertThat(metrics.reworkRate()).isEqualTo("missing");
        assertThat(metrics.sessionCompletionRate()).isEqualTo("missing");
        assertThat(metrics.templateAssemblySuccessRate()).isEqualTo("missing");
    }

    @Test
    void computes_rates_from_real_events() {
        int seq = 0;
        for (String turn : new String[]{"t1", "t2", "t3", "t4"}) {
            String session = "s" + turn.substring(1);
            publish("e" + (++seq), session, turn, "ASK", "chat", "OK", null);
            publish("e" + (++seq), session, turn, "MODEL_OUTPUT", "chat", "OK", null);
            publish("e" + (++seq), session, turn, "CODE_BLOCK", "chat", "OK", null);
        }
        publish("e" + (++seq), "s1", "t1", "ADOPT", "apply", "OK", null);
        publish("e" + (++seq), "s2", "t2", "ADOPT", "apply", "OK", null);
        publish("e" + (++seq), "s3", "t3", "RETRY", "chat", "OK", null);

        publish("e" + (++seq), "s1", "t1", "TOOL_CALL", "assemble_template", "OK", null);
        publish("e" + (++seq), "s2", "t2", "TOOL_CALL", "assemble_template", "OK", null);
        publish("e" + (++seq), "s3", "t3", "TOOL_CALL", "assemble_template", "ERROR", "TEMPLATE_MISS");

        writer.flush(Duration.ofSeconds(5));
        BaselineMetrics metrics = MetricsCalculator.calculate(repository.findAll());

        assertThat(metrics.onePassRate()).isEqualTo("0.7500");
        assertThat(metrics.adoptionRate()).isEqualTo("0.5000");
        assertThat(metrics.reworkRate()).isEqualTo("0.2500");
        assertThat(metrics.sessionCompletionRate()).isEqualTo("0.5000");
        assertThat(metrics.templateAssemblySuccessRate()).isEqualTo("0.6667");
        assertThat(metrics.modelSampleTurns()).isEqualTo(4);
        assertThat(metrics.codeSampleTurns()).isEqualTo(4);
        assertThat(metrics.askSampleSessions()).isEqualTo(4);
        assertThat(metrics.templateSampleCalls()).isEqualTo(3);
    }

    private void publish(String eventId, String sessionId, String turnId, String stage, String method,
                         String result, String errorCode) {
        publisher.publish(new TraceEvent(eventId, "trace-metrics", sessionId, turnId, stage, method,
                null, null, 1, result, errorCode));
    }
}
