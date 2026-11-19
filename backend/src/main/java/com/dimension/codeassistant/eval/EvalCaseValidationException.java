package com.dimension.codeassistant.eval;

/**
 * 用例不合法（缺必填字段、JSONL 解析失败）。
 */
public class EvalCaseValidationException extends RuntimeException {

    public EvalCaseValidationException(String message) {
        super(message);
    }

    public EvalCaseValidationException(String message, Throwable cause) {
        super(message, cause);
    }
}
