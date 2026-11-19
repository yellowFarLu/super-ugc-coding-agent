package com.dimension.codeassistant.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 真实 MySQL 上的埋点管线集成测试：幂等、异步、队列饱和降级。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password=",
        "observability.event.queue-capacity=4",
        "observability.event.spool-path=target/test-spool/trace-event-spool.jsonl"
})
class EventPublisherIT {

    private static final Path SPOOL = Path.of("target/test-spool/trace-event-spool.jsonl");

    @Autowired
    private EventPublisher publisher;

    @Autowired
    private AsyncEventWriter writer;

    @Autowired
    private EventRepository repository;

    @BeforeEach
    void setUp() throws IOException {
        repository.deleteAll();
        Files.deleteIfExists(SPOOL);
    }

    @Test
    void publish_is_idempotent_by_eventId() {
        TraceEvent event = new TraceEvent("e1", "t1", "s1", "u1", "ASK", "chat", "in", "out", 12, "OK", null);

        publisher.publish(event);
        publisher.publish(event);
        writer.flush(Duration.ofSeconds(5));

        assertThat(repository.count()).isEqualTo(1);
    }

    @Test
    void persists_events_with_correct_session_binding() {
        publisher.publish(new TraceEvent("e2", "t2", "session-a", "u1", "ASK", "chat", null, null, 1, "OK", null));
        publisher.publish(new TraceEvent("e3", "t2", "session-b", "u2", "ASK", "chat", null, null, 1, "OK", null));
        writer.flush(Duration.ofSeconds(5));

        List<TraceEvent> events = repository.findByTraceId("t2");
        assertThat(events).hasSize(2);
        assertThat(events).extracting(TraceEvent::sessionId).containsExactlyInAnyOrder("session-a", "session-b");
    }

    @Test
    void queue_saturation_degrades_to_local_spool_without_throwing() throws IOException {
        assertThatNoException().isThrownBy(() -> {
            for (int i = 0; i < 50; i++) {
                publisher.publish(new TraceEvent("sat-" + i, "t3", "s3", "u3", "ASK", "chat", null, null, 1, "OK", null));
            }
        });
        writer.flush(Duration.ofSeconds(10));

        long spooled = Files.exists(SPOOL) ? Files.readAllLines(SPOOL).size() : 0;
        // 每个事件必须要么落库、要么落入本地 spool，不允许静默丢弃。
        assertThat(repository.count() + spooled).isEqualTo(50);
    }
}
