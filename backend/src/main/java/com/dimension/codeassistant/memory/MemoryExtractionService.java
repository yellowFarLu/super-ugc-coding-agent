package com.dimension.codeassistant.memory;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import com.dimension.codeassistant.orchestration.PromptAssemblingModelClient;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionRepository;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class MemoryExtractionService {

    private static final Logger log = LoggerFactory.getLogger(MemoryExtractionService.class);
    private static final int MAX_ATTEMPTS = 3;
    private static final int MAX_MEMORIES_PER_TURN = 5;
    private static final long HEARTBEAT_SECONDS = 15;
    private static final Set<String> RESULT_FIELDS = Set.of("memories");
    private static final Set<String> ENTRY_FIELDS = Set.of("category", "name", "content");

    private final SessionRepository sessionRepository;
    private final UserMemorySettingsRepository settingsRepository;
    private final MemoryExtractionJobRepository jobRepository;
    private final UserMemoryRepository memoryRepository;
    private final PromptAssemblingModelClient modelClient;
    private final ObjectMapper objectMapper;
    private final ScheduledExecutorService heartbeatExecutor;

    public MemoryExtractionService(SessionRepository sessionRepository,
                                   UserMemorySettingsRepository settingsRepository,
                                   MemoryExtractionJobRepository jobRepository,
                                   UserMemoryRepository memoryRepository,
                                   PromptAssemblingModelClient modelClient,
                                   ObjectMapper objectMapper) {
        this.sessionRepository = sessionRepository;
        this.settingsRepository = settingsRepository;
        this.jobRepository = jobRepository;
        this.memoryRepository = memoryRepository;
        this.modelClient = modelClient;
        this.objectMapper = objectMapper;
        this.heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "memory-extraction-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
    }

    public void enqueue(String sessionId, String turnId, String userMessage, String assistantMessage) {
        try {
            SessionRecord session = sessionRepository.find(sessionId).orElse(null);
            if (session == null || !settingsRepository.isAutoEnabled(session.userId())) {
                return;
            }
            Instant now = Instant.now();
            jobRepository.insert(new MemoryExtractionJob(
                    UUID.randomUUID().toString(), session.userId(), sessionId, turnId,
                    userMessage, assistantMessage, "PENDING", 0, now, null, now, now));
        } catch (Exception ex) {
            log.warn("memory extraction enqueue skipped: {}", ex.getMessage());
        }
    }

    public void process(String jobId) {
        process(jobRepository.find(jobId).orElse(null));
    }

    void process(MemoryExtractionJob job) {
        if (job == null || !"RUNNING".equals(job.status())) {
            return;
        }
        String jobId = job.jobId();
        int attemptCount = job.attemptCount();
        ScheduledFuture<?> heartbeat = heartbeatExecutor.scheduleWithFixedDelay(
                () -> heartbeatSafely(jobId, attemptCount),
                HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);
        try {
            if (jobRepository.heartbeat(jobId, attemptCount) == 0) {
                return;
            }
            if (!settingsRepository.isAutoEnabled(job.userId())) {
                jobRepository.markSucceeded(jobId, attemptCount);
                return;
            }
            String response = modelClient.complete(buildExtractionRequest(job), null).content();
            MemoryExtractionResult result = parseResult(response);
            if (!settingsRepository.isAutoEnabled(job.userId())) {
                jobRepository.markSucceeded(jobId, attemptCount);
                return;
            }
            int index = 0;
            for (MemoryExtractionResult.Entry entry : result.memories()) {
                if (index++ >= MAX_MEMORIES_PER_TURN) {
                    break;
                }
                ValidMemory valid = validate(entry);
                if (valid == null) {
                    continue;
                }
                if (!settingsRepository.isAutoEnabled(job.userId())
                        || jobRepository.heartbeat(jobId, attemptCount) == 0) {
                    jobRepository.markSucceeded(jobId, attemptCount);
                    return;
                }
                memoryRepository.upsertAutomatic(job.userId(), valid.category(), valid.name(),
                        valid.content(), job.sessionId());
            }
            jobRepository.markSucceeded(jobId, attemptCount);
        } catch (Exception ex) {
            log.warn("memory extraction failed (attempt {}): {}", job.attemptCount(), ex.getMessage());
            if (job.attemptCount() >= MAX_ATTEMPTS) {
                jobRepository.markFailed(jobId, attemptCount, ex.getMessage());
            } else {
                long backoffSeconds = 1L << Math.max(0, job.attemptCount() - 1);
                jobRepository.markRetry(jobId, attemptCount, ex.getMessage(),
                        Instant.now().plusSeconds(backoffSeconds));
            }
        } finally {
            heartbeat.cancel(false);
        }
    }

    void heartbeatSafely(String jobId, int attemptCount) {
        try {
            jobRepository.heartbeat(jobId, attemptCount);
        } catch (Exception ex) {
            log.warn("memory extraction heartbeat failed (attempt {}): {}", attemptCount, ex.getMessage());
        }
    }

    @PreDestroy
    void stopHeartbeat() {
        heartbeatExecutor.shutdownNow();
    }

    private MemoryExtractionResult parseResult(String response) throws IOException {
        JsonNode root = objectMapper.readerFor(JsonNode.class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readValue(response);
        if (root == null || !root.isObject() || !root.path("memories").isArray()
                || !RESULT_FIELDS.equals(root.properties().stream().map(java.util.Map.Entry::getKey)
                        .collect(Collectors.toSet()))) {
            throw new IllegalArgumentException("invalid extraction result schema");
        }
        List<MemoryExtractionResult.Entry> entries = new ArrayList<>();
        for (JsonNode node : root.path("memories")) {
            if (!node.isObject()) {
                entries.add(null);
                continue;
            }
            if (!ENTRY_FIELDS.equals(node.properties().stream().map(java.util.Map.Entry::getKey)
                    .collect(Collectors.toSet()))) {
                throw new IllegalArgumentException("invalid extraction entry schema");
            }
            if (!isTextOrNull(node, "category") || !isTextOrNull(node, "name") || !isTextOrNull(node, "content")) {
                entries.add(null);
                continue;
            }
            entries.add(new MemoryExtractionResult.Entry(
                    text(node, "category"), text(node, "name"), text(node, "content")));
        }
        return new MemoryExtractionResult(entries);
    }

    private boolean isTextOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() || value.isTextual();
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.textValue();
    }

    private PromptRequest buildExtractionRequest(MemoryExtractionJob job) {
        String systemRules = """
                你是用户全局记忆提炼器。只提取可跨会话复用的稳定用户背景、偏好、工作约定、长期决策和事实。
                不提取一次性任务细节、临时代码片段或完整聊天原文；不提取密码、访问令牌、密钥等敏感信息。
                已有用户档案仅供去重，没有值得保存的信息时返回空数组。
                """;
        String taskConstraints = """
                只返回 JSON，不要 Markdown：
                {"memories":[{"category":"PREFERENCE","name":"回复语言","content":"偏好使用中文回复"}]}
                category 只能是 PROFILE、PREFERENCE、CONVENTION、DECISION、FACT；name 最长 128 字符，content 最长 2000 字符，最多 5 条。
                用户、来源和来源会话由服务端决定，不要在 JSON 中输出这些字段。
                """;
        String currentInput = """
                【本轮用户输入】
                %s
                【本轮完整助手回复】
                %s
                """.formatted(job.userMessage(), job.assistantMessage());
        return new PromptRequest("MEMORY_EXTRACTION", systemRules, taskConstraints,
                new MemoryQuery(job.userId(), job.sessionId(), null, "提取稳定用户记忆", "", false, false),
                null, null, List.of(), currentInput);
    }

    private ValidMemory validate(MemoryExtractionResult.Entry entry) {
        if (entry == null || entry.name() == null || entry.content() == null || entry.category() == null) {
            return null;
        }
        String name = entry.name().trim();
        String content = entry.content().trim();
        if (name.isEmpty() || name.length() > 128 || content.isEmpty() || content.length() > 2000) {
            return null;
        }
        try {
            return new ValidMemory(MemoryCategory.valueOf(entry.category()), name, content);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private record ValidMemory(MemoryCategory category, String name, String content) {
    }
}
