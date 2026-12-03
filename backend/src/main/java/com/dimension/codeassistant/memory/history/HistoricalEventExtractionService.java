package com.dimension.codeassistant.memory.history;

import com.dimension.codeassistant.memory.MemoryQuery;
import com.dimension.codeassistant.memory.PromptRequest;
import com.dimension.codeassistant.orchestration.PromptAssemblingModelClient;
import com.dimension.codeassistant.taskplan.TaskCheckpoint;
import com.dimension.codeassistant.taskplan.CheckpointStore;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class HistoricalEventExtractionService {

    private static final Logger log = LoggerFactory.getLogger(HistoricalEventExtractionService.class);
    private static final int MAX_JOBS_PER_RUN = 20;
    private static final int MAX_ATTEMPTS = 3;
    private static final int MAX_CHILDREN = 20;

    private final JdbcTemplate jdbcTemplate;
    private final CheckpointStore checkpointStore;
    private final PromptAssemblingModelClient modelClient;
    private final HistoricalEventStore historicalEventStore;
    private final EmbeddingClient embeddingClient;
    private final ObjectMapper objectMapper;

    public HistoricalEventExtractionService(JdbcTemplate jdbcTemplate, CheckpointStore checkpointStore,
                                            PromptAssemblingModelClient modelClient,
                                            HistoricalEventStore historicalEventStore,
                                            EmbeddingClient embeddingClient, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.checkpointStore = checkpointStore;
        this.modelClient = modelClient;
        this.historicalEventStore = historicalEventStore;
        this.embeddingClient = embeddingClient;
        this.objectMapper = objectMapper;
    }

    public void enqueue(String taskId, String userId, String sessionId, String projectId) {
        try {
            jdbcTemplate.update("""
                    INSERT IGNORE INTO historical_event_job
                        (job_id, task_id, user_id, session_id, project_id)
                    VALUES (?, ?, ?, ?, ?)
                    """, UUID.randomUUID().toString(), taskId, userId, sessionId,
                    projectId == null ? "" : projectId);
        } catch (RuntimeException ex) {
            log.warn("historical event extraction enqueue degraded taskId={} error={}", taskId, ex.toString());
        }
    }

    public void processDueJobs() {
        jdbcTemplate.update("""
                UPDATE historical_event_job
                SET status = 'PENDING', next_retry_at = CURRENT_TIMESTAMP(6)
                WHERE status = 'RUNNING' AND updated_at < ?
                """, Timestamp.from(Instant.now().minusSeconds(60)));
        for (int index = 0; index < MAX_JOBS_PER_RUN; index++) {
            HistoricalJob job = claimNext();
            if (job == null) {
                return;
            }
            process(job);
        }
    }

    private HistoricalJob claimNext() {
        List<String> ids = jdbcTemplate.query("""
                SELECT job_id FROM historical_event_job
                WHERE status = 'PENDING' AND next_retry_at <= CURRENT_TIMESTAMP(6)
                ORDER BY created_at, job_id LIMIT 1
                """, (rs, rowNum) -> rs.getString("job_id"));
        if (ids.isEmpty()) {
            return null;
        }
        String jobId = ids.get(0);
        int claimed = jdbcTemplate.update("""
                UPDATE historical_event_job
                SET status = 'RUNNING', attempts = attempts + 1
                WHERE job_id = ? AND status = 'PENDING'
                """, jobId);
        return claimed == 1 ? findJob(jobId) : null;
    }

    private void process(HistoricalJob job) {
        try {
            TaskSource task = findTask(job.taskId());
            Extraction extraction = extract(job, task);
            if (TaskStateValue.FAILED.name().equals(task.state()) && extraction.reflection().isBlank()) {
                markSucceeded(job);
                return;
            }
            saveEvents(job, task, extraction);
            markSucceeded(job);
        } catch (Exception ex) {
            log.warn("historical event extraction degraded taskId={} attempt={} error={}",
                    job.taskId(), job.attempts(), ex.toString());
            if (job.attempts() >= MAX_ATTEMPTS) {
                jdbcTemplate.update("""
                        UPDATE historical_event_job SET status = 'FAILED', last_error = ?
                        WHERE job_id = ? AND status = 'RUNNING' AND attempts = ?
                        """, ex.getMessage(), job.jobId(), job.attempts());
            } else {
                long backoffSeconds = 1L << Math.max(0, job.attempts() - 1);
                jdbcTemplate.update("""
                        UPDATE historical_event_job
                        SET status = 'PENDING', next_retry_at = ?, last_error = ?
                        WHERE job_id = ? AND status = 'RUNNING' AND attempts = ?
                        """, Timestamp.from(Instant.now().plusSeconds(backoffSeconds)), ex.getMessage(),
                        job.jobId(), job.attempts());
            }
        }
    }

    private Extraction extract(HistoricalJob job, TaskSource task) throws Exception {
        StringBuilder checkpoints = new StringBuilder();
        for (TaskCheckpoint checkpoint : checkpointStore.list(job.taskId())) {
            if (checkpoints.length() > 12000) {
                break;
            }
            checkpoints.append("步骤 ").append(checkpoint.stepIndex()).append(' ')
                    .append(checkpoint.state()).append(' ')
                    .append(abbreviate(checkpoint.payloadJson(), 2000)).append('\n');
        }
        String currentInput = """
                【任务真实终态】%s
                【任务目标原文，仅供提炼，不得原样写入事件库】%s
                【检查点，仅供提炼，不得复制完整工具载荷】%s
                """.formatted(task.state(), task.originalRequest(), checkpoints);
        String response = modelClient.complete(new PromptRequest(
                "HISTORICAL_EVENT_EXTRACTION",
                "你是历史事件提炼器。只输出可复用的目标、决策、执行摘要、结果与反思，不得复制原始敏感输入或完整工具载荷。",
                "只返回 JSON：{goal,decisions,executionSummary,outcome,reflection,childSummaries[]}。"
                        + "失败任务没有可复用经验时 reflection 返回空字符串；childSummaries 最多 20 条。",
                new MemoryQuery(job.userId(), job.sessionId(), job.taskId(), task.originalRequest(),
                        job.projectId(), false, false),
                null, null, List.of(), currentInput), null).content();
        JsonNode root = objectMapper.readerFor(JsonNode.class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(response);
        List<String> required = List.of("goal", "decisions", "executionSummary", "outcome", "reflection");
        for (String field : required) {
            if (!root.path(field).isTextual()) {
                throw new IllegalArgumentException("invalid historical extraction field: " + field);
            }
        }
        if (!root.path("childSummaries").isArray()) {
            throw new IllegalArgumentException("childSummaries must be an array");
        }
        List<String> children = new ArrayList<>();
        for (JsonNode child : root.path("childSummaries")) {
            if (!child.isTextual()) {
                throw new IllegalArgumentException("child summary must be text");
            }
            if (!child.textValue().isBlank() && children.size() < MAX_CHILDREN) {
                children.add(abbreviate(child.textValue(), 4000));
            }
        }
        return new Extraction(text(root, "goal"), text(root, "decisions"), text(root, "executionSummary"),
                text(root, "outcome"), text(root, "reflection"), List.copyOf(children));
    }

    private void saveEvents(HistoricalJob job, TaskSource task, Extraction extraction) {
        Instant now = Instant.now();
        String parentId = "history-" + job.jobId();
        HistoricalEvent parent = new HistoricalEvent(parentId, null, job.userId(), job.sessionId(), job.taskId(),
                job.projectId(), task.source(), extraction.goal(), extraction.decisions(),
                extraction.executionSummary(), extraction.outcome(), extraction.reflection(), 1L,
                objectMapper.createArrayNode(), true, "PENDING", now);
        List<HistoricalEvent> children = new ArrayList<>();
        List<float[]> vectors = new ArrayList<>();
        for (int index = 0; index < extraction.childSummaries().size(); index++) {
            children.add(new HistoricalEvent(parentId + "-child-" + index, parentId, job.userId(), job.sessionId(),
                    job.taskId(), job.projectId(), task.source(), null, null,
                    extraction.childSummaries().get(index), null, null, 1L,
                    objectMapper.createArrayNode(), true, "PENDING", now));
            vectors.add(embeddingClient.embed(extraction.childSummaries().get(index)));
        }
        historicalEventStore.saveParentWithChildren(parent, children, vectors);
    }

    private void markSucceeded(HistoricalJob job) {
        jdbcTemplate.update("""
                UPDATE historical_event_job SET status = 'SUCCEEDED', last_error = NULL
                WHERE job_id = ? AND status = 'RUNNING' AND attempts = ?
                """, job.jobId(), job.attempts());
    }

    private TaskSource findTask(String taskId) {
        List<TaskSource> tasks = jdbcTemplate.query("""
                SELECT state, source, original_request FROM agent_task WHERE task_id = ?
                """, (rs, rowNum) -> new TaskSource(rs.getString("state"), rs.getString("source"),
                rs.getString("original_request")), taskId);
        if (tasks.isEmpty()) {
            throw new IllegalStateException("historical extraction task not found: " + taskId);
        }
        return tasks.get(0);
    }

    private HistoricalJob findJob(String jobId) {
        return jdbcTemplate.queryForObject("""
                SELECT job_id, task_id, user_id, session_id, project_id, attempts
                FROM historical_event_job WHERE job_id = ?
                """, (rs, rowNum) -> mapJob(rs), jobId);
    }

    private HistoricalJob mapJob(ResultSet rs) throws SQLException {
        return new HistoricalJob(rs.getString("job_id"), rs.getString("task_id"), rs.getString("user_id"),
                rs.getString("session_id"), rs.getString("project_id"), rs.getInt("attempts"));
    }

    private static String text(JsonNode root, String field) {
        return abbreviate(root.path(field).textValue(), 6000);
    }

    private static String abbreviate(String value, int maxLength) {
        String safe = value == null ? "" : value;
        return safe.length() <= maxLength ? safe : safe.substring(0, maxLength);
    }

    private record HistoricalJob(String jobId, String taskId, String userId,
                                 String sessionId, String projectId, int attempts) {
    }

    private record TaskSource(String state, String source, String originalRequest) {
    }

    private record Extraction(String goal, String decisions, String executionSummary,
                              String outcome, String reflection, List<String> childSummaries) {
    }

    private enum TaskStateValue {
        FAILED
    }
}
