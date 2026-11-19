package com.dimension.codeassistant.observability;

import org.springframework.stereotype.Component;

/**
 * 埋点事件统一入口：校验字段后异步投递，调用方不感知落库细节。
 */
@Component
public class EventPublisher {

    private final AsyncEventWriter writer;

    public EventPublisher(AsyncEventWriter writer) {
        this.writer = writer;
    }

    public void publish(TraceEvent event) {
        writer.enqueue(event);
    }
}
