package com.dimension.codeassistant.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * SseEmitter 的安全封装：发送失败（如浏览器断开）不抛异常，返回 false 让调用方停止生成。
 */
public class SseSender {

    private static final Logger log = LoggerFactory.getLogger(SseSender.class);

    private final SseEmitter emitter;

    public SseSender(SseEmitter emitter) {
        this.emitter = emitter;
    }

    /** @return false 表示客户端已断开，应尽快停止生成 */
    public boolean send(String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
            return true;
        } catch (Exception ex) {
            log.debug("SSE 发送失败（客户端可能已断开）: {}", ex.getMessage());
            return false;
        }
    }

    public void complete() {
        try {
            emitter.complete();
        } catch (Exception ex) {
            log.debug("SSE complete 失败: {}", ex.getMessage());
        }
    }
}
