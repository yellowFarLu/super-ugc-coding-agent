package com.dimension.codeassistant.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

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
class UserMemoryRepositoryIT {

    @Autowired
    private UserMemorySettingsRepository settingsRepository;

    @Autowired
    private UserMemoryRepository memoryRepository;

    @Autowired
    private MemoryExtractionJobRepository jobRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void reset() {
        jobRepository.deleteAll();
        memoryRepository.deleteAll();
        settingsRepository.deleteAll();
    }

    @Test
    void settings_default_enabled_and_persist_changes() {
        assertThat(settingsRepository.isAutoEnabled("u1")).isTrue();

        settingsRepository.setAutoEnabled("u1", false);
        assertThat(settingsRepository.isAutoEnabled("u1")).isFalse();
        assertThat(settingsRepository.isAutoEnabled("u2")).isTrue();

        settingsRepository.setAutoEnabled("u1", true);
        assertThat(settingsRepository.isAutoEnabled("u1")).isTrue();
    }

    @Test
    void manual_crud_filters_and_checks_ownership() {
        UserMemory memory = memory("m1", "u1", MemoryCategory.PREFERENCE, "回复语言", "使用中文", MemorySource.MANUAL);
        memoryRepository.insert(memory);

        assertThat(memoryRepository.findOwned("m1", "u1")).get()
                .extracting(UserMemory::content, UserMemory::source)
                .containsExactly("使用中文", MemorySource.MANUAL);
        assertThat(memoryRepository.findOwned("m1", "u2")).isEmpty();
        assertThat(memoryRepository.list("u1", MemoryCategory.PREFERENCE, "中文"))
                .extracting(UserMemory::memoryId).containsExactly("m1");
        assertThat(memoryRepository.list("u1", MemoryCategory.PROFILE, null)).isEmpty();
        assertThat(memoryRepository.list("u1", null, "不存在")).isEmpty();

        assertThat(memoryRepository.updateManual("m1", "u2", MemoryCategory.FACT, "越权", "越权")).isFalse();
        assertThat(memoryRepository.updateManual("m1", "u1", MemoryCategory.FACT, "语言事实", "中文交流")).isTrue();
        assertThat(memoryRepository.findOwned("m1", "u1")).get()
                .extracting(UserMemory::category, UserMemory::name, UserMemory::content, UserMemory::source)
                .containsExactly(MemoryCategory.FACT, "语言事实", "中文交流", MemorySource.MANUAL);

        assertThat(memoryRepository.deleteOwned("m1", "u2")).isFalse();
        assertThat(memoryRepository.deleteOwned("m1", "u1")).isTrue();
        assertThat(memoryRepository.findOwned("m1", "u1")).isEmpty();
    }

    @Test
    void automatic_upsert_updates_only_automatic_rows() {
        assertThat(memoryRepository.upsertAutomatic("u1", MemoryCategory.PREFERENCE, "回复语言", "中文", "s1"))
                .isTrue();
        assertThat(memoryRepository.upsertAutomatic("u1", MemoryCategory.PREFERENCE, "回复语言", "简洁中文", "s2"))
                .isTrue();

        List<UserMemory> memories = memoryRepository.list("u1", null, null);
        assertThat(memories).hasSize(1);
        assertThat(memories.get(0).content()).isEqualTo("简洁中文");
        assertThat(memories.get(0).sourceSessionId()).isEqualTo("s2");

        memoryRepository.updateManual(memories.get(0).memoryId(), "u1", MemoryCategory.PREFERENCE, "回复语言", "手动内容");
        assertThat(memoryRepository.upsertAutomatic("u1", MemoryCategory.PREFERENCE, "回复语言", "自动覆盖", "s3"))
                .isFalse();
        assertThat(memoryRepository.findOwned(memories.get(0).memoryId(), "u1")).get()
                .extracting(UserMemory::content, UserMemory::sourceSessionId)
                .containsExactly("手动内容", "s2");
    }

    @Test
    void prompt_prioritizes_manual_then_recent_and_honors_limit() {
        memoryRepository.insert(memory("auto", "u1", MemoryCategory.FACT, "自动", "自动内容", MemorySource.AUTO));
        memoryRepository.insert(memory("manual", "u1", MemoryCategory.PREFERENCE, "手动", "手动内容", MemorySource.MANUAL));
        memoryRepository.insert(memory("other", "u2", MemoryCategory.FACT, "他人", "他人内容", MemorySource.MANUAL));
        jdbcTemplate.update("UPDATE user_memory SET updated_at = '2026-01-01 00:00:00' WHERE memory_id = 'manual'");
        jdbcTemplate.update("UPDATE user_memory SET updated_at = '2026-01-02 00:00:00' WHERE memory_id = 'auto'");

        assertThat(memoryRepository.listForPrompt("u1", 2))
                .extracting(UserMemory::memoryId).containsExactly("manual", "auto");
        assertThat(memoryRepository.listForPrompt("u1", 1))
                .extracting(UserMemory::memoryId).containsExactly("manual");
    }

    @Test
    void same_name_is_scoped_by_user() {
        memoryRepository.insert(memory("m1", "u1", MemoryCategory.FACT, "同名", "用户一", MemorySource.MANUAL));
        memoryRepository.insert(memory("m2", "u2", MemoryCategory.FACT, "同名", "用户二", MemorySource.MANUAL));

        assertThat(memoryRepository.list("u1", MemoryCategory.FACT, "同名"))
                .extracting(UserMemory::content).containsExactly("用户一");
        assertThat(memoryRepository.list("u2", MemoryCategory.FACT, "同名"))
                .extracting(UserMemory::content).containsExactly("用户二");
    }

    @Test
    void identical_automatic_upsert_refreshes_updated_at() {
        memoryRepository.insert(memory("auto", "u1", MemoryCategory.FACT, "事实", "相同内容", MemorySource.AUTO));
        Instant previous = Instant.parse("2026-01-01T00:00:00Z");
        jdbcTemplate.update("UPDATE user_memory SET updated_at = ? WHERE memory_id = 'auto'", java.sql.Timestamp.from(previous));

        memoryRepository.upsertAutomatic("u1", MemoryCategory.FACT, "事实", "相同内容", "source-session");

        assertThat(memoryRepository.findOwned("auto", "u1")).get()
                .extracting(UserMemory::updatedAt)
                .matches(updatedAt -> updatedAt.isAfter(previous));
    }

    @Test
    void job_claim_retry_recover_and_terminal_payload_cleanup() {
        Instant now = Instant.parse("2026-11-26T00:00:00Z");
        jobRepository.insert(job("j1", now));
        jobRepository.insert(job("j2", now.plusSeconds(60)));

        Optional<MemoryExtractionJob> claimed = jobRepository.claimNext(now);
        assertThat(claimed).get().extracting(MemoryExtractionJob::jobId, MemoryExtractionJob::status)
                .containsExactly("j1", "RUNNING");
        assertThat(jobRepository.claimNext(now)).isEmpty();

        jobRepository.markRetry("j1", 1, "temporary", now.plusSeconds(30));
        assertThat(jobRepository.find("j1")).get()
                .extracting(MemoryExtractionJob::status, MemoryExtractionJob::attemptCount, MemoryExtractionJob::lastError)
                .containsExactly("PENDING", 1, "temporary");

        jobRepository.claimNext(now.plusSeconds(30));
        Instant staleCutoff = Instant.now().plusSeconds(120);
        jobRepository.recoverStale(staleCutoff);
        assertThat(jobRepository.find("j1")).get().extracting(MemoryExtractionJob::status)
                .isEqualTo("PENDING");

        jobRepository.claimNext(staleCutoff);
        jobRepository.markSucceeded("j1", 3);
        MemoryExtractionJob succeeded = jobRepository.find("j1").orElseThrow();
        assertThat(succeeded.status()).isEqualTo("SUCCEEDED");
        assertThat(succeeded.userMessage()).isNull();
        assertThat(succeeded.assistantMessage()).isNull();

        jobRepository.claimNext(now.plusSeconds(60));
        jobRepository.markFailed("j2", 1, "final failure");
        MemoryExtractionJob failed = jobRepository.find("j2").orElseThrow();
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.userMessage()).isNull();
        assertThat(failed.assistantMessage()).isNull();
    }

    private UserMemory memory(String id, String userId, MemoryCategory category, String name,
                              String content, MemorySource source) {
        Instant now = Instant.now();
        return new UserMemory(id, userId, category, name, content, source,
                source == MemorySource.AUTO ? "source-session" : null, now, now);
    }

    private MemoryExtractionJob job(String id, Instant nextRetryAt) {
        Instant now = Instant.now();
        return new MemoryExtractionJob(id, "u1", "s1", "turn-" + id, "用户消息", "助手回复",
                "PENDING", 0, nextRetryAt, null, now, now);
    }
}
