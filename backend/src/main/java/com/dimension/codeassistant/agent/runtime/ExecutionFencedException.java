package com.dimension.codeassistant.agent.runtime;

/**
 * 数据库执行租约或写入步骤认领已失效：旧执行者不得继续写检查点、推进状态或启动副作用。
 */
public class ExecutionFencedException extends IllegalStateException {

    public ExecutionFencedException(String message) {
        super(message);
    }

    public ExecutionFencedException(String message, Throwable cause) {
        super(message, cause);
    }
}
