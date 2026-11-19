package com.dimension.codeassistant.apply;

/**
 * 写操作需要用户二次确认但请求未携带确认标记。
 */
public class ConfirmationRequiredException extends RuntimeException {

    public ConfirmationRequiredException(String message) {
        super(message);
    }
}
