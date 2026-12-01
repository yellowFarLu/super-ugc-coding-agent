package com.dimension.codeassistant.memory.historical;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import com.dimension.codeassistant.memory.handoff.Handoff;
import com.dimension.codeassistant.memory.handoff.HandoffAbandonedPath;
import com.dimension.codeassistant.memory.handoff.HandoffDataReference;
import com.dimension.codeassistant.memory.handoff.HandoffExecutedNode;
import com.dimension.codeassistant.memory.handoff.HandoffRepository;
import com.dimension.codeassistant.taskplan.CheckpointStore;
import com.dimension.codeassistant.taskplan.TaskCheckpoint;
import com.dimension.codeassistant.taskplan.TaskState;
import org.junit.jupiter.api.Test;

/**
 * 历史事件写侧提炼单测（设计稿 4.4.5）：enqueue → claim → 提炼 → embed → Milvus → MySQL。
 * 全部依赖用接口 fake 或子类覆盖，不连真实存储。验证：成功写入、失败任务经验门控、
 * embedding 不可用时重试、无交接跳过、Milvus 故障耗尽重试后终态失败。
 */
class HistoricalEventExtractionServiceTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void enqueue_then_processDueJobs_writes_milvus_and_mysql() {
        InMemoryJobRepository jobs = new InMemoryJobRepository();
        AtomicReference<HistoricalEvent> inserted = new AtomicReference<>();
        HistoricalEventExtractionService service = newService(jobs,
                Optional.of(handoff("task-1", "user-1", "sess-1", "COMPLETED", "实现登录功能")),
                List.of(checkpoint(0, TaskState.COMPLETED, "已生成登录方案")),
                embeddingOk(new float[]{0.1f, 0.2f}),
                milvusReturning(42L),
                inserted::set);

        service.enqueue("task-1", "user-1", "sess-1");

        assertThat(jobs.all()).hasSize(1);
        assertThat(jobs.all().get(0).status()).isEqualTo("PENDING");

        int processed = service.processDueJobs();

        assertThat(processed).isEqualTo(1);
        HistoricalEvent event = inserted.get();
        assertThat(event).isNotNull();
        assertThat(event.userId()).isEqualTo("user-1");
        assertThat(event.taskId()).isEqualTo("task-1");
        assertThat(event.sessionId()).isEqualTo("sess-1");
        assertThat(event.intent()).contains("实现登录功能");
        assertThat(event.summary()).contains("已生成登录方案");
        assertThat(event.eventType()).isEqualTo("COMPLETED");
        assertThat(event.milvusId()).isEqualTo(42L);
        assertThat(event.embeddingModel()).isEqualTo("test-embedding");
        assertThat(event.active()).isTrue();
        assertThat(jobs.all().get(0).status()).isEqualTo("SUCCEEDED");
    }

    @Test
    void failed_task_without_reusable_checkpoint_is_skipped() {
        InMemoryJobRepository jobs = new InMemoryJobRepository();
        AtomicReference<HistoricalEvent> inserted = new AtomicReference<>();
        HistoricalEventExtractionService service = newService(jobs,
                Optional.of(handoff("task-2", "user-1", "sess-1", "FAILED", "失败需求")),
                List.of(),
                embeddingOk(new float[]{0.1f}),
                milvusReturning(7L),
                inserted::set);

        service.enqueue("task-2", "user-1", "sess-1");
        service.processDueJobs();

        assertThat(inserted.get()).isNull();
        assertThat(jobs.all().get(0).status()).isEqualTo("SUCCEEDED");
    }

    @Test
    void failed_task_with_reusable_checkpoint_is_written() {
        InMemoryJobRepository jobs = new InMemoryJobRepository();
        AtomicReference<HistoricalEvent> inserted = new AtomicReference<>();
        HistoricalEventExtractionService service = newService(jobs,
                Optional.of(handoff("task-3", "user-1", "sess-1", "FAILED", "失败需求")),
                List.of(checkpoint(0, TaskState.COMPLETED, "有用的中间产物")),
                embeddingOk(new float[]{0.1f}),
                milvusReturning(8L),
                inserted::set);

        service.enqueue("task-3", "user-1", "sess-1");
        service.processDueJobs();

        assertThat(inserted.get()).isNotNull();
        assertThat(inserted.get().summary()).contains("有用的中间产物");
    }

    @Test
    void embedding_unavailable_marks_retry_without_writing() {
        InMemoryJobRepository jobs = new InMemoryJobRepository();
        AtomicReference<HistoricalEvent> inserted = new AtomicReference<>();
        HistoricalEventExtractionService service = newService(jobs,
                Optional.of(handoff("task-4", "user-1", "sess-1", "COMPLETED", "需求")),
                List.of(checkpoint(0, TaskState.COMPLETED, "x")),
                embeddingEmpty(),
                milvusReturning(1L),
                inserted::set);

        service.enqueue("task-4", "user-1", "sess-1");
        int processed = service.processDueJobs();

        assertThat(processed).isEqualTo(1);
        assertThat(inserted.get()).isNull();
        HistoricalEventJob job = jobs.all().get(0);
        assertThat(job.status()).isEqualTo("PENDING");
        assertThat(job.attemptCount()).isEqualTo(1);
        assertThat(job.nextRetryAt()).isAfter(NOW);
    }

    @Test
    void missing_handoff_marks_succeeded_without_writing() {
        InMemoryJobRepository jobs = new InMemoryJobRepository();
        AtomicReference<HistoricalEvent> inserted = new AtomicReference<>();
        HistoricalEventExtractionService service = newService(jobs,
                Optional.empty(),
                List.of(),
                embeddingOk(new float[]{0.1f}),
                milvusReturning(1L),
                inserted::set);

        service.enqueue("task-5", "user-1", "sess-1");
        service.processDueJobs();

        assertThat(inserted.get()).isNull();
        assertThat(jobs.all().get(0).status()).isEqualTo("SUCCEEDED");
    }

    @Test
    void milvus_failure_retries_then_fails_after_max_attempts() {
        InMemoryJobRepository jobs = new InMemoryJobRepository();
        HistoricalEventExtractionService service = newService(jobs,
                Optional.of(handoff("task-6", "user-1", "sess-1", "COMPLETED", "需求")),
                List.of(checkpoint(0, TaskState.COMPLETED, "x")),
                embeddingOk(new float[]{0.1f}),
                milvusThrowing(),
                e -> { });

        service.enqueue("task-6", "user-1", "sess-1");
        // 用 Instant.MAX 驱动领取，使退避到未来的重试作业在下一轮立即可领，模拟时间推进
        for (int i = 0; i < 10 && !"FAILED".equals(jobs.all().get(0).status()); i++) {
            service.processDueJobs(Instant.MAX);
        }

        HistoricalEventJob job = jobs.all().get(0);
        assertThat(job.status()).isEqualTo("FAILED");
        assertThat(job.lastError()).contains("milvus");
        assertThat(job.attemptCount()).isEqualTo(3);
    }

    // ---- fake wiring ----

    private HistoricalEventExtractionService newService(InMemoryJobRepository jobs,
            Optional<Handoff> handoff, List<TaskCheckpoint> checkpoints, EmbeddingProvider embedding,
            MilvusEventStore milvus, Consumer<HistoricalEvent> insertSink) {
        HandoffRepository handoffs = new HandoffRepository() {
            @Override public Optional<Handoff> findByTaskId(String taskId) { return handoff; }
            @Override public List<HandoffExecutedNode> listExecutedNodes(String taskId) { return List.of(); }
            @Override public List<HandoffDataReference> listDataReferences(String taskId) { return List.of(); }
            @Override public List<HandoffAbandonedPath> listAbandonedPaths(String taskId) { return List.of(); }
            @Override public void saveExecutedNode(HandoffExecutedNode node) { }
            @Override public Optional<Handoff> findLatestResumableBySession(String sessionId) { return Optional.empty(); }
        };
        CheckpointStore checkpointStore = new CheckpointStore(null) {
            @Override public List<TaskCheckpoint> list(String taskId) { return checkpoints; }
        };
        HistoricalEventRepository events = new HistoricalEventRepository() {
            @Override public void insert(HistoricalEvent event) { insertSink.accept(event); }
            @Override public List<HistoricalEvent> findByEventIds(List<String> eventIds) { return List.of(); }
            @Override public Optional<HistoricalEvent> findByEventId(String eventId) { return Optional.empty(); }
            @Override public void deactivate(String eventId) { }
        };
        return new HistoricalEventExtractionService(jobs, events, milvus, embedding,
                checkpointStore, handoffs, "test-embedding");
    }

    private static Handoff handoff(String taskId, String userId, String sessionId,
                                   String status, String originalRequirement) {
        return new Handoff(taskId, userId, sessionId, status, originalRequirement,
                "当前目标", "doc-v1", null, null, 0, NOW, NOW);
    }

    private static TaskCheckpoint checkpoint(int step, TaskState state, String payload) {
        return new TaskCheckpoint("task", step, state, "{\"summary\":\"" + payload + "\"}", NOW);
    }

    private static EmbeddingProvider embeddingOk(float[] vector) {
        return new EmbeddingProvider() {
            @Override public boolean isAvailable() { return true; }
            @Override public Optional<float[]> embed(String text) { return Optional.of(vector); }
        };
    }

    private static EmbeddingProvider embeddingEmpty() {
        return new EmbeddingProvider() {
            @Override public boolean isAvailable() { return false; }
            @Override public Optional<float[]> embed(String text) { return Optional.empty(); }
        };
    }

    private static MilvusEventStore milvusReturning(long milvusId) {
        return new MilvusEventStore() {
            @Override public boolean isAvailable() { return true; }
            @Override public void ensureCollection() { }
            @Override public long insert(String eventId, String userId, float[] vector) { return milvusId; }
            @Override public List<String> search(String userId, float[] vector, int topK) { return List.of(); }
        };
    }

    private static MilvusEventStore milvusThrowing() {
        return new MilvusEventStore() {
            @Override public boolean isAvailable() { return false; }
            @Override public void ensureCollection() { throw new IllegalStateException("milvus down"); }
            @Override public long insert(String eventId, String userId, float[] vector) {
                throw new IllegalStateException("milvus insert failed");
            }
            @Override public List<String> search(String userId, float[] vector, int topK) { return List.of(); }
        };
    }

    // ---- in-memory job repository fake ----

    static final class InMemoryJobRepository implements HistoricalEventJobRepository {
        private final List<HistoricalEventJob> rows = new ArrayList<>();

        List<HistoricalEventJob> all() { return new ArrayList<>(rows); }

        private void replace(HistoricalEventJob job) {
            for (int i = 0; i < rows.size(); i++) {
                if (rows.get(i).jobId().equals(job.jobId())) {
                    rows.set(i, job);
                    return;
                }
            }
            rows.add(job);
        }

        private HistoricalEventJob copy(HistoricalEventJob j, String status, int attempts,
                                        Instant nextRetry, String error) {
            return new HistoricalEventJob(j.jobId(), j.taskId(), j.userId(), j.sessionId(),
                    status, attempts, nextRetry, error, j.createdAt(), j.updatedAt());
        }

        @Override public void insert(HistoricalEventJob job) { rows.add(job); }
        @Override public Optional<HistoricalEventJob> find(String jobId) {
            return rows.stream().filter(j -> j.jobId().equals(jobId)).findFirst();
        }
        @Override public Optional<HistoricalEventJob> claimNext(Instant now) {
            for (HistoricalEventJob j : rows) {
                if ("PENDING".equals(j.status())
                        && (j.nextRetryAt() == null || !j.nextRetryAt().isAfter(now))) {
                    HistoricalEventJob running = copy(j, "RUNNING", j.attemptCount(), j.nextRetryAt(), j.lastError());
                    replace(running);
                    return Optional.of(running);
                }
            }
            return Optional.empty();
        }
        @Override public void markSucceeded(String jobId, int attemptCount) {
            find(jobId).ifPresent(j -> replace(copy(j, "SUCCEEDED", j.attemptCount(), j.nextRetryAt(), j.lastError())));
        }
        @Override public void markFailed(String jobId, int attemptCount, String error) {
            find(jobId).ifPresent(j -> replace(copy(j, "FAILED", j.attemptCount(), j.nextRetryAt(), error)));
        }
        @Override public void markRetry(String jobId, int attemptCount, String error, Instant nextRetryAt) {
            find(jobId).ifPresent(j -> replace(copy(j, "PENDING", j.attemptCount() + 1, nextRetryAt, error)));
        }
        @Override public int recoverStale(Instant cutoff) { return 0; }
        @Override public void deleteAll() { rows.clear(); }
    }
}
