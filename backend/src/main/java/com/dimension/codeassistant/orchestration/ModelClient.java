package com.dimension.codeassistant.orchestration;

/**
 * 真实模型调用抽象。实现必须调用真实 LLM 端点，不得返回桩数据。
 */
public interface ModelClient {

    String complete(String prompt);
}
