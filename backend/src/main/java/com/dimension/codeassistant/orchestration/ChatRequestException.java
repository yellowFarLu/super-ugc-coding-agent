package com.dimension.codeassistant.orchestration;

/**
 * 对话入口的可预期冲突/非法请求。errorCode 同时用于 HTTP 响应体与 SSE error 事件。
 */
public class ChatRequestException extends RuntimeException {

    private final String errorCode;

    public ChatRequestException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String errorCode() {
        return errorCode;
    }
}
