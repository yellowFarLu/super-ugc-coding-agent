package com.dimension.codeassistant.memory.historical;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * 无密钥/未启用时安全降级，不阻断主链路（设计稿 4.4.7）。
 */
class DashScopeEmbeddingProviderTest {

    @Test
    void unavailable_without_api_key() {
        DashScopeEmbeddingProvider provider = new DashScopeEmbeddingProvider(
                true, "text-embedding-v3",
                "https://dashscope.aliyuncs.com/compatible-mode/v1", "", 5);

        assertThat(provider.isAvailable()).isFalse();
        assertThat(provider.embed("任何文本")).isEqualTo(Optional.empty());
    }

    @Test
    void unavailable_when_disabled() {
        DashScopeEmbeddingProvider provider = new DashScopeEmbeddingProvider(
                false, "text-embedding-v3",
                "https://dashscope.aliyuncs.com/compatible-mode/v1", "key", 5);

        assertThat(provider.isAvailable()).isFalse();
        assertThat(provider.embed("任何文本")).isEqualTo(Optional.empty());
    }
}
