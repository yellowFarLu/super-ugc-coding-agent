package com.dimension.codeassistant.memory.historical;

import java.util.Optional;

/**
 * 文本→向量抽象。无密钥/未启用/调用失败时 {@link #embed} 返回 empty，
 * 由调用方降级（设计稿 4.4.7）。
 */
public interface EmbeddingProvider {

    boolean isAvailable();

    Optional<float[]> embed(String text);
}
