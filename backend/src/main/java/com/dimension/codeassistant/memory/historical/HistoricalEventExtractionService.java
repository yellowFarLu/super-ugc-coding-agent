package com.dimension.codeassistant.memory.historical;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import com.dimension.codeassistant.memory.handoff.Handoff;
import com.dimension.codeassistant.memory.handoff.HandoffRepository;
import com.dimension.codeassistant.taskplan.CheckpointStore;
import com.dimension.codeassistant.taskplan.TaskCheckpoint;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 历史事件写侧提炼服务（设计稿 4.4.5）。
 *
 * <p>任务完成后由调用方 {@link #enqueue} 入队；{@link HistoricalExtractionWorker} 轮询
 * {@link #processDueJobs}：领取作业 → 从交接清单（原始需求/状态）与 checkpoint（执行路径）构建摘要 →
 * 向量化 → 写 Milvus 向量 → 写 MySQL 元数据。任一环节失败按指数退避重试，耗尽后终态失败。
 *
 * <p>失败任务只有在存在可复用 checkpoint 经验时才写入（设计稿 4.4.5）。原始敏感输入与完整工具载荷
 * 不直接入库：摘要仅含原始需求、状态与缩写后的 checkpoint 载荷。
 *
 * <p>当前采用确定性摘要（不调用 LLM），保证无模型密钥时写侧链路仍可端到端运行与测试；
 * LLM 精修摘要可作为后续增强替换 {@link #buildSummary}。
 */
@Service
public class HistoricalEventExtractionService {

    private static final Logger log = LoggerFactory.getLogger(HistoricalEventExtractionService.class);
    private static final int MAX_ATTEMPTS = 3;
    private static final int MAX_JOBS_PER_RUN = 20;
    private static final int PAYLOAD_ABBREV_LIMIT = 300;
    private static final int SUMMARY_LIMIT = 6000;
    private static final int INTENT_LIMIT = 2000;

    private final HistoricalEventJobRepository jobRepository;
    private final HistoricalEventRepository eventRepository;
    private final MilvusEventStore milvusEventStore;
    private final EmbeddingProvider embeddingProvider;
    private final CheckpointStore checkpointStore;
    private final HandoffRepository handoffRepository;
    private final String embeddingModel;

    public HistoricalEventExtractionService(HistoricalEventJobRepository jobRepository,
                                            HistoricalEventRepository eventRepository,
                                            MilvusEventStore milvusEventStore,
                                            EmbeddingProvider embeddingProvider,
                                            CheckpointStore checkpointStore,
                                            HandoffRepository handoffRepository,
                                            @Value("${assistant.memory.embedding.model:default}") String embeddingModel) {
        this.jobRepository = jobRepository;
        this.eventRepository = eventRepository;
        this.milvusEventStore = milvusEventStore;
        this.embeddingProvider = embeddingProvider;
        this.checkpointStore = checkpointStore;
        this.handoffRepository = handoffRepository;
        this.embeddingModel = embeddingModel;
    }

    /**
     * 入队一个待提炼任务。task_id 唯一，重复入队会被唯一键拦截（幂等）。
     */
    public void enqueue(String taskId, String userId, String sessionId) {
        if (taskId == null || taskId.isBlank() || userId == null || userId.isBlank()) {
            return;
        }
        try {
            Instant now = Instant.now();
            jobRepository.insert(new HistoricalEventJob(
                    "hej-" + taskId, taskId, userId, sessionId, "PENDING", 0, now, null, now, now));
        } catch (Exception ex) {
            // 唯一键冲突表示该任务已入队/已提炼，忽略；其余异常也不阻断主流程
            log.debug("historical event extraction enqueue skipped for task {}: {}", taskId, ex.getMessage());
        }
    }

    /** 处理所有到期作业，返回处理数量。供 worker 定时调用与单测直接驱动。 */
    public int processDueJobs() {
        return processDueJobs(Instant.now());
    }

    /** 包级重载：允许测试注入可控的「当前时间」，验证退避重试时序。 */
    int processDueJobs(Instant now) {
        jobRepository.recoverStale(now.minus(60, ChronoUnit.SECONDS));
        int processed = 0;
        for (int i = 0; i < MAX_JOBS_PER_RUN; i++) {
            Optional<HistoricalEventJob> claimed = jobRepository.claimNext(now);
            if (claimed.isEmpty()) {
                break;
            }
            process(claimed.get());
            processed++;
        }
        return processed;
    }

    void process(HistoricalEventJob job) {
        if (job == null || !"RUNNING".equals(job.status())) {
            return;
        }
        String jobId = job.jobId();
        int attempt = job.attemptCount();
        try {
            Optional<Handoff> handoffOpt = handoffRepository.findByTaskId(job.taskId());
            if (handoffOpt.isEmpty()) {
                jobRepository.markSucceeded(jobId, attempt);
                return;
            }
            Handoff handoff = handoffOpt.get();
            List<TaskCheckpoint> checkpoints = checkpointStore.list(job.taskId());

            // 失败任务只有在形成可复用经验时才写入（设计稿 4.4.5）
            if ("FAILED".equalsIgnoreCase(handoff.status()) && !hasReusableExperience(checkpoints)) {
                jobRepository.markSucceeded(jobId, attempt);
                return;
            }

            String summary = buildSummary(handoff, checkpoints);
            if (summary.isBlank()) {
                jobRepository.markSucceeded(jobId, attempt);
                return;
            }

            Optional<float[]> vector = embeddingProvider.embed(summary);
            if (vector.isEmpty() || vector.get().length == 0) {
                throw new IllegalStateException("embedding unavailable or empty");
            }

            String eventId = eventIdFor(job.taskId());
            long milvusId = milvusEventStore.insert(eventId, job.userId(), vector.get());
            HistoricalEvent event = new HistoricalEvent(
                    eventId, job.userId(), job.sessionId(), job.taskId(),
                    truncate(handoff.originalRequirement(), INTENT_LIMIT),
                    truncate(summary, SUMMARY_LIMIT),
                    handoff.status(), milvusId, embeddingModel, true, Instant.now(), Instant.now());
            eventRepository.insert(event);
            jobRepository.markSucceeded(jobId, attempt);
        } catch (Exception ex) {
            log.warn("historical event extraction failed for task {} (attempt {}): {}",
                    job.taskId(), attempt, ex.getMessage());
            if (attempt >= MAX_ATTEMPTS) {
                jobRepository.markFailed(jobId, attempt, ex.getMessage());
            } else {
                long backoffSeconds = 1L << Math.max(0, attempt - 1);
                jobRepository.markRetry(jobId, attempt, ex.getMessage(),
                        Instant.now().plusSeconds(backoffSeconds));
            }
        }
    }

    private boolean hasReusableExperience(List<TaskCheckpoint> checkpoints) {
        return checkpoints.stream().anyMatch(c -> c.payloadJson() != null && !c.payloadJson().isBlank());
    }

    private String buildSummary(Handoff handoff, List<TaskCheckpoint> checkpoints) {
        StringBuilder sb = new StringBuilder();
        sb.append("需求：").append(nullToEmpty(handoff.originalRequirement())).append('\n');
        sb.append("状态：").append(nullToEmpty(handoff.status()));
        if (handoff.currentGoal() != null && !handoff.currentGoal().isBlank()) {
            sb.append("；当前目标：").append(handoff.currentGoal());
        }
        sb.append('\n');
        if (!checkpoints.isEmpty()) {
            sb.append("已执行步骤：\n");
            for (TaskCheckpoint checkpoint : checkpoints) {
                sb.append("- [").append(checkpoint.state()).append("] ")
                        .append(abbreviate(checkpoint.payloadJson())).append('\n');
            }
        }
        return sb.toString().trim();
    }

    private static String eventIdFor(String taskId) {
        return "evt-" + taskId;
    }

    private static String abbreviate(String payload) {
        if (payload == null || payload.isEmpty()) {
            return "";
        }
        return payload.length() > PAYLOAD_ABBREV_LIMIT
                ? payload.substring(0, PAYLOAD_ABBREV_LIMIT) + "…"
                : payload;
    }

    private static String truncate(String value, int limit) {
        if (value == null || value.length() <= limit) {
            return value;
        }
        return value.substring(0, limit);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
