package com.dimension.codeassistant.agent.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.dimension.codeassistant.taskplan.TaskEvent;
import com.dimension.codeassistant.taskplan.TaskState;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class AgentTaskStoreIT {

    @Autowired
    private AgentTaskStore store;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void reset() {
        jdbcTemplate.update("DELETE FROM agent_task_event");
        jdbcTemplate.update("DELETE FROM agent_task_document");
        jdbcTemplate.update("DELETE FROM agent_task");
        jdbcTemplate.update("DELETE FROM agent_session_lock");
    }

    @Test
    void session_lock_allows_one_active_task() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<String> first = executor.submit(() -> createAfterStart("task-lock-1", ready, start));
            Future<String> second = executor.submit(() -> createAfterStart("task-lock-2", ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("CREATED", "REJECTED");
        } finally {
            executor.shutdownNow();
        }

        AgentTask active = store.findActive("session-lock").orElseThrow();
        assertThat(active.sessionId()).isEqualTo("session-lock");
        assertThat(active.userId()).isEqualTo("user-lock");
        assertThat(active.source()).isEqualTo("CHAT");
        assertThat(active.state()).isEqualTo(TaskState.PENDING);
        assertThat(active.active()).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM agent_task WHERE active_session_id = 'session-lock'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT original_request FROM agent_task WHERE task_id = ?", String.class, active.taskId()))
                .isEqualTo("create a task");
    }

    @Test
    void task_events_keep_task_step_and_document_version() {
        AgentTask created = store.create("task-events", "session-events", "user-events", "CHAT", "build");
        store.transition(created.taskId(), TaskEvent.START, null, 1);

        assertThatThrownBy(() -> store.transition(created.taskId(), TaskEvent.CLARIFY, null, 1))
                .hasRootCauseInstanceOf(IllegalArgumentException.class);
        AgentTask waiting = store.transition(created.taskId(), TaskEvent.CLARIFY, WaitReason.QUESTION, 1);
        assertThat(waiting.state()).isEqualTo(TaskState.WAITING_CONFIRM);
        assertThat(waiting.waitReason()).isEqualTo(WaitReason.QUESTION);

        Instant createdAt = Instant.parse("2026-11-27T01:02:03.123456Z");
        store.appendEvent(new AgentTaskEvent(
                "event-1", created.taskId(), "step-1", 3, "trace-1", "turn-1", "TOOL_CALL",
                25L, "SUCCEEDED", null, objectMapper.createObjectNode().put("attempt", 1), createdAt));

        AgentTask running = store.transition(created.taskId(), TaskEvent.CONFIRM, null, 2);
        assertThat(running.state()).isEqualTo(TaskState.RUNNING);
        assertThat(running.waitReason()).isNull();
        assertThat(running.currentStep()).isEqualTo(2);

        assertThat(store.events(created.taskId())).singleElement().satisfies(event -> {
            assertThat(event.eventId()).isEqualTo("event-1");
            assertThat(event.taskId()).isEqualTo(created.taskId());
            assertThat(event.stepId()).isEqualTo("step-1");
            assertThat(event.documentVersion()).isEqualTo(3);
            assertThat(event.traceId()).isEqualTo("trace-1");
            assertThat(event.turnId()).isEqualTo("turn-1");
            assertThat(event.type()).isEqualTo("TOOL_CALL");
            assertThat(event.durationMs()).isEqualTo(25L);
            assertThat(event.status()).isEqualTo("SUCCEEDED");
            assertThat(event.metadata().path("attempt").asInt()).isEqualTo(1);
            assertThat(event.createdAt()).isEqualTo(createdAt);
        });
    }

    @Test
    void current_view_filters_by_session() {
        AgentTask owned = store.create("task-view", "session-view", "user-view", "CHAT", "write document");
        store.create("task-other", "session-other", "user-other", "CHAT", "other document");
        Instant confirmedAt = Instant.parse("2026-11-27T02:03:04.123456Z");
        jdbcTemplate.update("""
                INSERT INTO agent_task_document
                    (task_id, document_version, markdown, sources_json, assumptions_json,
                     content_hash, confirmed_by, confirmed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, owned.taskId(), 2, "# Plan", "[{\"docId\":\"doc-1\",\"filename\":\"a.pdf\","
                        + "\"versionNo\":4,\"pageNo\":5,\"snippet\":\"source\"}]",
                "[\"assumption\"]", "hash-2", "user-view", Timestamp.from(confirmedAt));
        jdbcTemplate.update("UPDATE agent_task SET current_document_version = 2 WHERE task_id = ?", owned.taskId());
        store.appendEvent(new AgentTaskEvent(
                "event-view", owned.taskId(), "step-view", 2, "trace-view", "turn-view", "DOCUMENT",
                0L, "SUCCEEDED", null, null, Instant.parse("2026-11-27T02:04:05Z")));

        assertThat(store.getOwned(owned.taskId(), "session-other")).isNull();
        assertThat(store.currentView("missing-session")).isEmpty();
        AgentTaskView view = store.currentView("session-view").orElseThrow();
        assertThat(view.task().taskId()).isEqualTo(owned.taskId());
        assertThat(view.task().currentDocumentVersion()).isEqualTo(2);
        assertThat(view.document()).isNotNull();
        assertThat(view.document().markdown()).isEqualTo("# Plan");
        assertThat(view.document().sources()).containsExactly(
                new DocumentSource("doc-1", "a.pdf", 4, 5, "source"));
        assertThat(view.document().assumptions()).containsExactly("assumption");
        assertThat(view.document().contentHash()).isEqualTo("hash-2");
        assertThat(view.document().confirmedBy()).isEqualTo("user-view");
        assertThat(view.document().confirmedAt()).isEqualTo(confirmedAt);
        assertThat(view.recentEvents()).extracting(AgentTaskEvent::eventId).containsExactly("event-view");
        assertThat(store.currentView("session-other").orElseThrow().task().taskId()).isEqualTo("task-other");
    }

    private String createAfterStart(String taskId, CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("timed out waiting to start");
        }
        try {
            store.create(taskId, "session-lock", "user-lock", "CHAT", "create a task");
            return "CREATED";
        } catch (RuntimeException ex) {
            assertThat(ex).hasRootCauseInstanceOf(IllegalStateException.class);
            return "REJECTED";
        }
    }
}
