package com.dimension.codeassistant.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.dimension.codeassistant.session.MessageRepository;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionRepository;
import com.dimension.codeassistant.session.SessionService;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class UserMemoryServiceIT {

    @Autowired
    private UserMemoryService memoryService;

    @Autowired
    private UserMemoryRepository memoryRepository;

    @Autowired
    private UserMemorySettingsRepository settingsRepository;

    @Autowired
    private SessionService sessionService;

    @Autowired
    private SessionRepository sessionRepository;

    @Autowired
    private MessageRepository messageRepository;

    @BeforeEach
    void reset() {
        memoryRepository.deleteAll();
        settingsRepository.deleteAll();
        messageRepository.deleteAll();
        sessionRepository.deleteAll();
    }

    @Test
    void settings_default_and_manual_crud_remain_available_when_disabled() {
        assertThat(memoryService.settings("u1").autoEnabled()).isTrue();
        memoryService.setAutoEnabled("u1", false);
        assertThat(memoryService.settings("u1").autoEnabled()).isFalse();

        UserMemory created = memoryService.create("u1", MemoryCategory.PREFERENCE, "回复语言", "使用中文");
        assertThat(created.source()).isEqualTo(MemorySource.MANUAL);
        assertThat(memoryService.list("u1", MemoryCategory.PREFERENCE, "中文"))
                .extracting(UserMemory::memoryId).containsExactly(created.memoryId());

        UserMemory updated = memoryService.update(created.memoryId(), "u1",
                MemoryCategory.CONVENTION, "交流约定", "简洁中文");
        assertThat(updated.category()).isEqualTo(MemoryCategory.CONVENTION);
        assertThat(updated.content()).isEqualTo("简洁中文");
        assertThat(updated.source()).isEqualTo(MemorySource.MANUAL);

        memoryService.delete(created.memoryId(), "u1");
        assertThat(memoryService.list("u1", null, null)).isEmpty();
    }

    @Test
    void prompt_fragment_is_scoped_and_marks_current_instruction_priority() {
        SessionRecord mine = sessionService.create("u1", "我的会话");
        SessionRecord other = sessionService.create("u2", "他人会话");
        memoryService.create("u1", MemoryCategory.PREFERENCE, "回复语言", "中文回复");
        memoryService.create("u2", MemoryCategory.FACT, "私密事实", "不应注入");

        String fragment = memoryService.promptFragment(mine.sessionId());
        assertThat(fragment).contains("参考数据", "当前用户指令优先", "回复语言", "中文回复");
        assertThat(fragment).doesNotContain("私密事实", "不应注入");
        assertThat(memoryService.promptFragment(other.sessionId())).contains("私密事实");
    }

    @Test
    void prompt_fragment_empty_when_disabled_or_session_missing() {
        SessionRecord session = sessionService.create("u1", "会话");
        memoryService.create("u1", MemoryCategory.FACT, "事实", "内容");
        memoryService.setAutoEnabled("u1", false);

        assertThat(memoryService.promptFragment(session.sessionId())).isEmpty();
        assertThat(memoryService.promptFragment("missing")).isEmpty();
    }

    @Test
    void prompt_fragment_limits_items_and_total_characters() {
        SessionRecord session = sessionService.create("u1", "会话");
        for (int i = 0; i < 25; i++) {
            memoryService.create("u1", MemoryCategory.FACT, "事实" + i, "内容" + i);
        }
        String limitedItems = memoryService.promptFragment(session.sessionId());
        assertThat(limitedItems.split("\\[", -1)).hasSize(21);

        memoryRepository.deleteAll();
        for (int i = 0; i < 5; i++) {
            memoryService.create("u1", MemoryCategory.FACT, "长事实" + i, "x".repeat(2000));
        }
        assertThat(memoryService.promptFragment(session.sessionId()).length()).isLessThanOrEqualTo(6000);
    }

    @Test
    void prompt_path_preserves_items_beyond_legacy_limit_for_assembler() {
        sessionService.create("u1", "新路径原始档案");
        for (int i = 0; i < 21; i++) {
            memoryService.create("u1", MemoryCategory.FACT, "事实" + i, "short");
        }

        String prompt = memoryService.promptFragmentForUser("u1");

        assertThat(prompt).contains("事实20").contains("事实0");
    }

    @Test
    void validates_text_category_and_ownership() {
        UserMemory created = memoryService.create("u1", MemoryCategory.FACT, "事实", "内容");

        assertThatThrownBy(() -> memoryService.create("u1", MemoryCategory.FACT, " ", "内容"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> memoryService.create("u1", MemoryCategory.FACT, "事实", " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> memoryService.create("u1", null, "事实", "内容"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> memoryService.update(created.memoryId(), "u2",
                MemoryCategory.FACT, "事实", "越权"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不存在");
        assertThatThrownBy(() -> memoryService.delete("missing", "u1"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不存在");
    }
}
