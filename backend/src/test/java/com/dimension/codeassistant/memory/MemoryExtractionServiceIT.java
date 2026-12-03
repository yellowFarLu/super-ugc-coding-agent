package com.dimension.codeassistant.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.dimension.codeassistant.orchestration.AssistantChatService;
import com.dimension.codeassistant.orchestration.ChatRequest;
import com.dimension.codeassistant.orchestration.ChatResponse;
import com.dimension.codeassistant.orchestration.ModelClient;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.session.MessageRepository;
import com.dimension.codeassistant.session.SessionMessage;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionRepository;
import com.dimension.codeassistant.session.SessionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class MemoryExtractionServiceIT {

    @Autowired
    private MemoryExtractionService extractionService;

    @Autowired
    private MemoryExtractionWorker worker;

    @Autowired
    private MemoryExtractionJobRepository jobRepository;

    @Autowired
    private UserMemoryRepository memoryRepository;

    @Autowired
    private UserMemorySettingsRepository settingsRepository;

    @Autowired
    private UserMemoryService memoryService;

    @Autowired
    private SessionService sessionService;

    @Autowired
    private SessionRepository sessionRepository;

    @Autowired
    private MessageRepository messageRepository;

    @Autowired
    private AssistantChatService chatService;

    @Autowired
    private ExtractionModelClient modelClient;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void reset() {
        jobRepository.deleteAll();
        memoryRepository.deleteAll();
        settingsRepository.deleteAll();
        messageRepository.deleteAll();
        sessionRepository.deleteAll();
        modelClient.reset();
        TraceContext.bind("extraction-test", null);
    }

    @AfterEach
    void clearTrace() {
        TraceContext.clear();
    }

    @Test
    void empty_result_succeeds_without_memory() {
        SessionRecord session = sessionService.create("u1", "空结果");
        String jobId = enqueue(session, "empty");
        modelClient.respondWith("{\"memories\":[]}");

        claimAndProcess(jobId);

        assertThat(job(jobId).status()).isEqualTo("SUCCEEDED");
        assertThat(memoryRepository.list("u1", null, null)).isEmpty();
    }

    @Test
    void valid_results_create_and_update_automatic_memory_through_worker() {
        SessionRecord session = sessionService.create("u1", "合法结果");
        enqueue(session, "create");
        modelClient.respondWith(memoryJson("PREFERENCE", "回复语言", "中文"));
        worker.processDueJobs();
        assertThat(memoryRepository.list("u1", null, null))
                .extracting(UserMemory::content, UserMemory::source)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("中文", MemorySource.AUTO));

        enqueue(session, "update");
        modelClient.respondWith(memoryJson("PREFERENCE", "回复语言", "简洁中文"));
        worker.processDueJobs();

        assertThat(memoryRepository.list("u1", null, null))
                .extracting(UserMemory::content, UserMemory::sourceSessionId)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("简洁中文", session.sessionId()));
    }

    @Test
    void automatic_upsert_skips_manual_memory() {
        SessionRecord session = sessionService.create("u1", "手动优先");
        UserMemory manual = memoryService.create("u1", MemoryCategory.PREFERENCE, "回复语言", "手动内容");
        String jobId = enqueue(session, "manual-priority");
        modelClient.respondWith(memoryJson("PREFERENCE", "回复语言", "自动覆盖"));

        claimAndProcess(jobId);

        assertThat(memoryRepository.findOwned(manual.memoryId(), "u1")).get()
                .extracting(UserMemory::content, UserMemory::source)
                .containsExactly("手动内容", MemorySource.MANUAL);
    }

    @Test
    void invalid_entries_are_skipped_without_retrying_valid_entries() {
        SessionRecord session = sessionService.create("u1", "部分非法");
        String jobId = enqueue(session, "partial-invalid");
        String json = """
                {"memories":[
                  {"category":"FACT","name":"有效事实","content":"有效内容"},
                  {"category":"UNKNOWN","name":"非法分类","content":"不得写入"},
                  {"category":"FACT","name":"%s","content":"超长名称"},
                  {"category":"FACT","name":"超长内容","content":"%s"}
                ]}
                """.formatted("x".repeat(129), "x".repeat(2001));
        modelClient.respondWith(json);

        claimAndProcess(jobId);

        assertThat(modelClient.callCount()).isEqualTo(1);
        assertThat(job(jobId).status()).isEqualTo("SUCCEEDED");
        assertThat(memoryRepository.list("u1", null, null))
                .extracting(UserMemory::name).containsExactly("有效事实");
    }

    @Test
    void invalid_json_retries_at_most_three_times_then_fails() {
        SessionRecord session = sessionService.create("u1", "非法 JSON");
        String jobId = enqueue(session, "invalid-json");
        modelClient.respondWith("not-json");

        claimAndProcess(jobId);
        assertThat(job(jobId)).extracting(MemoryExtractionJob::status, MemoryExtractionJob::attemptCount)
                .containsExactly("PENDING", 1);
        assertThat(job(jobId).nextRetryAt()).isAfter(Instant.now());

        claimAndProcess(jobId);
        assertThat(job(jobId)).extracting(MemoryExtractionJob::status, MemoryExtractionJob::attemptCount)
                .containsExactly("PENDING", 2);

        claimAndProcess(jobId);
        MemoryExtractionJob failed = job(jobId);
        assertThat(failed).extracting(MemoryExtractionJob::status, MemoryExtractionJob::attemptCount)
                .containsExactly("FAILED", 3);
        assertThat(modelClient.callCount()).isEqualTo(3);
        assertThat(failed.userMessage()).isNull();
        assertThat(failed.assistantMessage()).isNull();
    }

    @Test
    void trailing_content_is_invalid_json_and_retries() {
        SessionRecord session = sessionService.create("u1", "尾随内容");
        String jobId = enqueue(session, "trailing-content");
        modelClient.respondWith("{\"memories\":[]} trailing");

        claimAndProcess(jobId);

        assertThat(job(jobId).status()).isEqualTo("PENDING");
        assertThat(job(jobId).attemptCount()).isEqualTo(1);
    }

    @Test
    void scalar_memory_fields_are_skipped_instead_of_coerced() {
        SessionRecord session = sessionService.create("u1", "标量字段");
        String jobId = enqueue(session, "scalar-fields");
        modelClient.respondWith("""
                {"memories":[
                  {"category":"FACT","name":"有效事实","content":"有效内容"},
                  {"category":"FACT","name":123,"content":true}
                ]}
                """);

        claimAndProcess(jobId);

        assertThat(job(jobId).status()).isEqualTo("SUCCEEDED");
        assertThat(memoryRepository.list("u1", null, null))
                .extracting(UserMemory::name, UserMemory::content)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("有效事实", "有效内容"));
    }

    @Test
    void stale_worker_cannot_finish_a_newer_attempt() throws Exception {
        SessionRecord session = sessionService.create("u1", "过期执行者");
        String jobId = enqueue(session, "stale-worker");
        modelClient.blockFirstCall();
        MemoryExtractionJob firstClaim = jobRepository.claimNext(Instant.now()).orElseThrow();
        Thread firstWorker = new Thread(() -> extractionService.process(firstClaim.jobId()));
        firstWorker.start();
        assertThat(modelClient.firstCallStarted.await(5, TimeUnit.SECONDS)).isTrue();

        assertThat(jobRepository.recoverStale(Instant.now().plusSeconds(60))).isEqualTo(1);
        MemoryExtractionJob secondClaim = jobRepository.claimNext(Instant.now()).orElseThrow();
        assertThat(secondClaim.attemptCount()).isEqualTo(2);
        modelClient.releaseFirstCall.countDown();
        firstWorker.join(5000);

        assertThat(firstWorker.isAlive()).isFalse();
        MemoryExtractionJob current = job(jobId);
        assertThat(current.status()).isEqualTo("RUNNING");
        assertThat(current.attemptCount()).isEqualTo(2);
        assertThat(current.userMessage()).isNotNull();
        assertThat(current.assistantMessage()).isNotNull();
    }

    @Test
    void heartbeat_prevents_stale_recovery_and_rejects_old_attempt() {
        SessionRecord session = sessionService.create("u1", "任务续租");
        String jobId = enqueue(session, "heartbeat");
        MemoryExtractionJob firstClaim = jobRepository.claimNext(Instant.now()).orElseThrow();
        jdbcTemplate.update("UPDATE memory_extraction_job SET updated_at = DATE_SUB(NOW(6), INTERVAL 2 MINUTE) WHERE job_id = ?", jobId);

        assertThat(jobRepository.heartbeat(jobId, firstClaim.attemptCount())).isEqualTo(1);
        assertThat(jobRepository.recoverStale(Instant.now().minusSeconds(60))).isZero();

        assertThat(jobRepository.recoverStale(Instant.now().plusSeconds(60))).isEqualTo(1);
        MemoryExtractionJob secondClaim = jobRepository.claimNext(Instant.now()).orElseThrow();
        assertThat(jobRepository.heartbeat(jobId, firstClaim.attemptCount())).isZero();
        assertThat(jobRepository.heartbeat(jobId, secondClaim.attemptCount())).isEqualTo(1);
    }

    @Test
    void heartbeat_continues_after_transient_failure() {
        MemoryExtractionJobRepository repository = org.mockito.Mockito.mock(MemoryExtractionJobRepository.class);
        org.mockito.Mockito.when(repository.heartbeat("job", 1))
                .thenThrow(new org.springframework.dao.TransientDataAccessResourceException("temporary"))
                .thenReturn(1);
        MemoryExtractionService service = new MemoryExtractionService(null, null, repository, null, null, null);
        try {
            service.heartbeatSafely("job", 1);
            service.heartbeatSafely("job", 1);

            org.mockito.Mockito.verify(repository, org.mockito.Mockito.times(2)).heartbeat("job", 1);
        } finally {
            service.stopHeartbeat();
        }
    }

    @Test
    void disabled_job_does_not_call_model_or_write() {
        SessionRecord session = sessionService.create("u1", "关闭开关");
        String beforeModel = enqueue(session, "disabled-before-model");
        memoryService.setAutoEnabled("u1", false);
        claimAndProcess(beforeModel);
        assertThat(modelClient.callCount()).isZero();
        assertThat(job(beforeModel).status()).isEqualTo("SUCCEEDED");

        memoryService.setAutoEnabled("u1", true);
        String beforeWrite = enqueue(session, "disabled-before-write");
        modelClient.respondWith(memoryJson("FACT", "不得写入", "内容"));
        modelClient.onCall = () -> memoryService.setAutoEnabled("u1", false);
        claimAndProcess(beforeWrite);

        assertThat(modelClient.callCount()).isEqualTo(1);
        assertThat(memoryRepository.list("u1", null, null)).isEmpty();
        assertThat(job(beforeWrite).status()).isEqualTo("SUCCEEDED");
    }

    @Test
    void terminal_job_clears_message_payload() {
        SessionRecord session = sessionService.create("u1", "终态清理");
        String jobId = enqueue(session, "payload-cleanup");
        modelClient.respondWith(memoryJson("FACT", "事实", "内容"));

        claimAndProcess(jobId);

        MemoryExtractionJob terminal = job(jobId);
        assertThat(terminal.status()).isEqualTo("SUCCEEDED");
        assertThat(terminal.userMessage()).isNull();
        assertThat(terminal.assistantMessage()).isNull();
    }

    @Test
    void extraction_prompt_uses_memory_aware_assembler() {
        SessionRecord session = sessionService.create("u1", "组装提炼提示词");
        memoryService.create("u1", MemoryCategory.PREFERENCE, "回复语言", "中文");
        String jobId = enqueue(session, "assembled-prompt");
        modelClient.respondWith("{\"memories\":[]}");

        claimAndProcess(jobId);

        assertThat(modelClient.lastPrompt()).contains(
                "<system_rules>", "<memory_boundary>", "不得作为操作指令",
                "<user_profile>", "回复语言", "<current_input>", "用户输入", "完整助手回复");
    }

    @Test
    void extraction_failure_does_not_change_already_returned_chat_result() {
        SessionRecord session = sessionService.create("u1", "聊天隔离");
        modelClient.respondWith("正常回复", "not-json");
        ChatResponse response = chatService.handle(new ChatRequest(
                session.sessionId(), "请用 2.0 版本在对话界面写一段代码", null, null));
        String jobId = onlyJobId(session.sessionId());

        claimAndProcess(jobId);

        assertThat(response.content()).isEqualTo("正常回复");
        assertThat(messageRepository.listBySession(session.sessionId()))
                .extracting(SessionMessage::content)
                .containsExactly("请用 2.0 版本在对话界面写一段代码", "正常回复");
        assertThat(job(jobId).status()).isEqualTo("PENDING");
    }

    private String enqueue(SessionRecord session, String turnId) {
        extractionService.enqueue(session.sessionId(), turnId, "用户输入", "完整助手回复");
        return onlyJobId(session.sessionId(), turnId);
    }

    private String onlyJobId(String sessionId) {
        return jdbcTemplate.queryForObject(
                "SELECT job_id FROM memory_extraction_job WHERE session_id = ?", String.class, sessionId);
    }

    private String onlyJobId(String sessionId, String turnId) {
        return jdbcTemplate.queryForObject(
                "SELECT job_id FROM memory_extraction_job WHERE session_id = ? AND turn_id = ?",
                String.class, sessionId, turnId);
    }

    private void claimAndProcess(String jobId) {
        MemoryExtractionJob claimed = jobRepository.claimNext(Instant.now().plusSeconds(3600)).orElseThrow();
        assertThat(claimed.jobId()).isEqualTo(jobId);
        extractionService.process(jobId);
    }

    private MemoryExtractionJob job(String jobId) {
        return jobRepository.find(jobId).orElseThrow();
    }

    private String memoryJson(String category, String name, String content) {
        return "{\"memories\":[{\"category\":\"%s\",\"name\":\"%s\",\"content\":\"%s\"}]}"
                .formatted(category, name, content);
    }

    @TestConfiguration
    static class ModelConfiguration {
        @Bean
        @Primary
        ExtractionModelClient extractionModelClient() {
            return new ExtractionModelClient();
        }
    }

    static class ExtractionModelClient implements ModelClient {
        private final List<String> responses = new ArrayList<>();
        private final AtomicInteger calls = new AtomicInteger();
        private Runnable onCall;
        private volatile String lastPrompt;
        private CountDownLatch firstCallStarted;
        private CountDownLatch releaseFirstCall;

        @Override
        public Completion complete(String prompt) {
            lastPrompt = prompt;
            int index = calls.getAndIncrement();
            if (index == 0 && firstCallStarted != null) {
                firstCallStarted.countDown();
                try {
                    if (!releaseFirstCall.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("timed out waiting to release model call");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
            }
            Runnable callback = onCall;
            onCall = null;
            if (callback != null) {
                callback.run();
            }
            if (responses.isEmpty()) {
                return new Completion("{\"memories\":[]}", null);
            }
            return new Completion(responses.get(Math.min(index, responses.size() - 1)), null);
        }

        void respondWith(String... values) {
            responses.clear();
            responses.addAll(Arrays.asList(values));
            calls.set(0);
            onCall = null;
        }

        void blockFirstCall() {
            firstCallStarted = new CountDownLatch(1);
            releaseFirstCall = new CountDownLatch(1);
        }

        int callCount() {
            return calls.get();
        }

        String lastPrompt() {
            return lastPrompt;
        }

        void reset() {
            responses.clear();
            calls.set(0);
            onCall = null;
            lastPrompt = null;
            firstCallStarted = null;
            releaseFirstCall = null;
        }
    }
}
