package com.dimension.codeassistant.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class CodeBlockExtractorTest {

    @Test
    void extracts_multiple_fenced_blocks() {
        String content = "说明\n```lua\nprint('a')\n```\n中间\n```javascript\nlet x = 1;\n```\n";
        List<String> blocks = CodeBlockExtractor.extract(content);
        assertThat(blocks).containsExactly("print('a')\n", "let x = 1;\n");
    }

    @Test
    void returns_empty_for_plain_text() {
        assertThat(CodeBlockExtractor.extract("没有代码")).isEmpty();
        assertThat(CodeBlockExtractor.extract(null)).isEmpty();
    }
}
