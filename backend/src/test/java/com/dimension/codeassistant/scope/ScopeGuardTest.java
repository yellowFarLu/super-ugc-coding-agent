package com.dimension.codeassistant.scope;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * 规则层纯函数验证，不依赖模型与数据库。
 */
class ScopeGuardTest {

    @Test
    void blocks_weather_chitchat() {
        assertThat(ScopeGuard.ruleVerdict("今天天气怎么样").kind()).isEqualTo(ScopeDecision.Kind.OUT_OF_SCOPE);
        assertThat(ScopeGuard.ruleVerdict("今天天气怎么样").reason()).isEqualTo("CHITCHAT");
    }

    @Test
    void blocks_other_language_even_if_message_says_script() {
        ScopeDecision decision = ScopeGuard.ruleVerdict("帮我写一个 python 爬虫脚本");
        assertThat(decision.kind()).isEqualTo(ScopeDecision.Kind.OUT_OF_SCOPE);
        assertThat(decision.reason()).isEqualTo("OTHER_LANGUAGE");
    }

    @Test
    void blocks_professional_advice() {
        assertThat(ScopeGuard.ruleVerdict("炒股怎么稳定赚钱").reason()).isEqualTo("PROFESSIONAL_ADVICE");
    }

    @Test
    void allows_gameplay_requirement() {
        assertThat(ScopeGuard.ruleVerdict("帮我做一个背包界面").kind()).isEqualTo(ScopeDecision.Kind.IN_SCOPE);
    }

    @Test
    void allows_editor_script_question() {
        ScopeDecision decision = ScopeGuard.ruleVerdict("这段 Lua 脚本为什么报错");
        assertThat(decision.kind()).isEqualTo(ScopeDecision.Kind.IN_SCOPE);
        assertThat(decision.reason()).isEqualTo("IN_SCOPE_ANCHOR");
    }

    @Test
    void hard_anchor_overrides_rule_so_game_system_is_not_blocked() {
        assertThat(ScopeGuard.ruleVerdict("易次元里怎么做天气系统界面").kind())
                .isEqualTo(ScopeDecision.Kind.IN_SCOPE);
    }

    @Test
    void allows_knowledge_base_question_without_model_classification() {
        ScopeDecision decision = ScopeGuard.ruleVerdict("你的知识库有哪些知识");
        assertThat(decision.kind()).isEqualTo(ScopeDecision.Kind.IN_SCOPE);
        assertThat(decision.reason()).isEqualTo("IN_SCOPE_ANCHOR");
    }

    @Test
    void ambiguous_message_needs_model_check() {
        assertThat(ScopeGuard.ruleVerdict("给我一点灵感").kind()).isEqualTo(ScopeDecision.Kind.UNCERTAIN);
    }

    @Test
    void blank_message_is_not_blocked() {
        assertThat(ScopeGuard.ruleVerdict("  ").kind()).isEqualTo(ScopeDecision.Kind.IN_SCOPE);
    }
}
