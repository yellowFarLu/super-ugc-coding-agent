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

    /**
     * 最终回答由 Runtime 分块回放；块间短暂停顿让浏览器按真实流式节奏渲染，
     * 避免整段答案在一帧内到达导致“正在输出”状态完全不可见。
     */
    private static final long DELTA_PAUSE_MILLIS = 12L;

    private final SseEmitter emitter;

    public SseSender(SseEmitter emitter) {
        this.emitter = emitter;
    }

    /** @return false 表示客户端已断开，应尽快停止生成 */
    public boolean send(String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
            paceDelta(event);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception ex) {
            log.debug("SSE 发送失败（客户端可能已断开）: {}", ex.getMessage());
            return false;
        }
    }

    private static void paceDelta(String event) throws InterruptedException {
        if ("delta".equals(event)) {
            Thread.sleep(DELTA_PAUSE_MILLIS);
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
