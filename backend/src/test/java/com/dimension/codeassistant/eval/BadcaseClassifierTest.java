package com.dimension.codeassistant.eval;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BadcaseClassifierTest {

    private final BadcaseClassifier classifier = new BadcaseClassifier();

    @Test
    void unknown_api_call_is_classified_as_api() {
        assertThat(classifier.classify("播放音乐", "调用 PlayMusic() 即可",
                "attempt to call a nil value (global 'PlayMusic')"))
                .isEqualTo(BadcaseType.API);
    }

    @Test
    void missing_res_id_is_classified_as_asset() {
        assertThat(classifier.classify("换成这张图", "SetSprite('resId')", "resId 为空，素材不存在"))
                .isEqualTo(BadcaseType.ASSET);
    }

    @Test
    void syntax_error_is_classified_as_syntax() {
        assertThat(classifier.classify("修一下", "local x = 1", "SyntaxError: unexpected symbol near 'if'"))
                .isEqualTo(BadcaseType.SYNTAX);
    }

    @Test
    void missing_project_context_is_classified_as_context() {
        assertThat(classifier.classify("接着上次的写", "请提供更多信息", "助手读不到工程内容"))
                .isEqualTo(BadcaseType.CONTEXT);
    }

    @Test
    void knowledge_miss_is_classified_as_recall() {
        assertThat(classifier.classify("这个 API 怎么用", "没查到相关文档", null))
                .isEqualTo(BadcaseType.RECALL);
    }

    @Test
    void unmatched_turn_is_other() {
        assertThat(classifier.classify("你好", "你好，有什么可以帮你？", null))
                .isEqualTo(BadcaseType.OTHER);
    }

    @Test
    void error_signal_wins_over_user_input_keywords() {
        assertThat(classifier.classify("素材 resId 怎么填", "设置 resId", "SyntaxError: ')' expected"))
                .isEqualTo(BadcaseType.SYNTAX);
    }
}
