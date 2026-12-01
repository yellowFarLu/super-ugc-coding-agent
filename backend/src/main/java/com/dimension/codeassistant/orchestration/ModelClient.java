package com.dimension.codeassistant.orchestration;

import java.math.BigDecimal;

/**
 * 真实模型调用抽象。实现必须调用真实 LLM 端点，不得返回桩数据。
 */
public interface ModelClient {

    Completion complete(String prompt);

    /** 带图片的补全；imageDataUrl 为 data: URL（base64），无图传 null。默认实现忽略图片。 */
    default Completion complete(String prompt, String imageDataUrl) {
        return complete(prompt);
    }

    /**
     * 流式补全：每收到一段增量立即回调，返回累计完整内容与供应商实际用量。
     * onDelta 返回 false 表示调用方已不需要后续内容（如客户端断开），实现应尽快终止读取。
     */
    default Completion completeStream(String prompt, String imageDataUrl, DeltaConsumer onDelta) {
        Completion completion = complete(prompt, imageDataUrl);
        onDelta.onDelta(completion.content());
        return completion;
    }

    record Completion(String content, Usage usage) {
    }

    record Usage(Long inputTokens, Long outputTokens, Long totalTokens, BigDecimal estimatedCostYuan) {
    }

    @FunctionalInterface
    interface DeltaConsumer {
        /** @return false 表示停止生成 */
        boolean onDelta(String delta);
    }
}
