package com.dimension.codeassistant.gateway;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import com.dimension.codeassistant.orchestration.ChatRequestException;
import com.dimension.codeassistant.orchestration.ModelUnavailableException;
import com.dimension.codeassistant.observability.TraceContext;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 统一的 SSE 流执行器：控制器先返回 emitter，再在独立线程里真正调用模型并推送事件。
 * 必须在独立线程执行——若在控制器线程里同步 send，Spring 会把所有事件攒到方法返回后一次性写出，退化成假流式。
 * 请求级 trace 上下文（MDC）不会跨线程继承，这里显式捕获并重新绑定。
 */
@Component
public class SseStreams {

    private static final Logger log = LoggerFactory.getLogger(SseStreams.class);

    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "sse-stream");
        thread.setDaemon(true);
        return thread;
    });

    /** 启动一条 SSE 流；超时时间 0 表示不限制（模型响应可能持续数十秒）。 */
    public SseEmitter start(Consumer<SseSender> work) {
        SseEmitter emitter = new SseEmitter(0L);
        SseSender sender = new SseSender(emitter);
        String traceId = TraceContext.traceId();
        String sessionId = TraceContext.sessionId();
        emitter.onError(ex -> sender.complete());
        emitter.onTimeout(sender::complete);
        executor.execute(() -> {
            TraceContext.bind(traceId, sessionId);
            try {
                work.accept(sender);
            } catch (ModelUnavailableException ex) {
                sender.send("error", Map.of("code", ex.errorCode(), "message", message(ex)));
            } catch (ChatRequestException ex) {
                sender.send("error", Map.of("code", ex.errorCode(), "message", message(ex)));
            } catch (Exception ex) {
                log.error("SSE 流处理失败", ex);
                sender.send("error", Map.of("code", "STREAM_FAILED", "message", message(ex)));
            } finally {
                sender.complete();
                TraceContext.clear();
            }
        });
        return emitter;
    }

    private static String message(Exception ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
