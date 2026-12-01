package com.dimension.codeassistant.clarify;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 真实 MySQL 验证澄清要素识别、2 次上限与重置，不使用任何桩实现。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class ClarifyServiceIT {

    @Autowired
    private ClarifyService clarifyService;

    @Autowired
    private ClarifyAttemptRepository repository;

    @BeforeEach
    void reset() {
        repository.deleteAll();
    }

    @Test
    void missing_version_clarifies_twice_then_falls_back() {
        ClarifyDecision first = clarifyService.detect("s1", "帮我在背包界面加一个字段");
        assertThat(first.needsClarify()).isTrue();
        assertThat(first.fallback()).isFalse();
        assertThat(first.missingElements()).containsExactly("version");
        assertThat(first.questions()).isNotEmpty();
        assertThat(first.attempt()).isEqualTo(1);

        ClarifyDecision second = clarifyService.detect("s1", "帮我在背包界面加一个字段");
        assertThat(second.needsClarify()).isTrue();
        assertThat(second.attempt()).isEqualTo(2);

        ClarifyDecision third = clarifyService.detect("s1", "帮我在背包界面加一个字段");
        assertThat(third.needsClarify()).isFalse();
        assertThat(third.fallback()).isTrue();
        assertThat(third.missingElements()).containsExactly("version");
    }

    @Test
    void merges_pending_requirement_with_clarification_answer() {
        String session = "s-merge-" + System.nanoTime();
        String original = "2.0 修改血量";

        ClarifyDecision first = clarifyService.detect(session, original);
        assertThat(first.needsClarify()).isTrue();
        assertThat(first.missingElements()).containsExactly("target");

        ClarifyDecision completed = clarifyService.detect(session, "修改 角色");

        assertThat(completed.needsClarify()).isFalse();
        assertThat(completed.fallback()).isFalse();
        assertThat(completed.resolvedMessage()).contains(original).contains("修改 角色");
        assertThat(clarifyService.detect(session, "2.0 修改 角色").resolvedMessage())
                .isEqualTo("2.0 修改 角色");
    }

    @Test
    void complete_request_resets_attempt_counter() {
        clarifyService.detect("s2", "帮我在背包界面加一个字段");
        assertThat(repository.current("s2")).isEqualTo(1);

        ClarifyDecision complete = clarifyService.detect("s2", "用 2.0 版本在对话界面加一段剧情");
        assertThat(complete.needsClarify()).isFalse();
        assertThat(repository.current("s2")).isZero();

        ClarifyDecision again = clarifyService.detect("s2", "帮我在背包界面加一个字段");
        assertThat(again.attempt()).isEqualTo(1);
    }

    @Test
    void missing_target_is_reported() {
        ClarifyDecision decision = clarifyService.detect("s3", "用 2.0 版本加一个功能");

        assertThat(decision.needsClarify()).isTrue();
        assertThat(decision.missingElements()).containsExactly("target");
        assertThat(decision.questions()).anyMatch(q -> q.contains("界面"));
    }

    @Test
    void plain_question_is_not_clarified() {
        ClarifyDecision decision = clarifyService.detect("s4", "这个函数是做什么的？");

        assertThat(decision.needsClarify()).isFalse();
        assertThat(decision.fallback()).isFalse();
        assertThat(repository.current("s4")).isZero();
    }
}
