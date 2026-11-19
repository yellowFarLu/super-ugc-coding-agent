package com.dimension.codeassistant.taskplan;

/**
 * 仅允许状态机定义的边；其他流转一律失败。
 */
public class IllegalStateTransitionException extends RuntimeException {

    public IllegalStateTransitionException(TaskState from, TaskEvent event) {
        super("illegal task transition: " + from + " --" + event + "-->");
    }
}
