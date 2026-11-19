package com.dimension.codeassistant.knowledge;

/**
 * Task 3：知识检索入参校验失败（如版本缺失/无法解析）时抛出。
 * 属于调用方编程错误，不做降级——必须显式修正入参。
 */
public class KnowledgeValidationException extends RuntimeException {

    public KnowledgeValidationException(String message) {
        super(message);
    }
}
