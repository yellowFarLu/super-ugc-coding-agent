package com.dimension.codeassistant.orchestration;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import com.dimension.codeassistant.agent.runtime.ResponseSink;
import com.dimension.codeassistant.agent.runtime.StartTask;
import com.dimension.codeassistant.agent.runtime.TaskResult;
import com.dimension.codeassistant.agent.runtime.UnifiedAgentRuntime;
import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.EditorBridgeException;
import com.dimension.codeassistant.context.ProjectContext;
import com.dimension.codeassistant.context.ProjectContextService;
import com.dimension.codeassistant.gateway.SseSender;
import com.dimension.codeassistant.observability.Digests;
import com.dimension.codeassistant.observability.EventPublisher;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.observability.TraceEvent;
import com.dimension.codeassistant.taskplan.TaskState;
import org.springframework.stereotype.Service;

/**
 * 编辑器选区动作：分析 / 优化 / 纠错。优先作用于当前选中代码，无选区则作用于当前文档全文。
 * 不再直接调用 ModelClient，而是作为 Runtime 的 EDITOR 来源任务执行；旧 SSE 事件与最终 content 保持不变。
 */
@Service
public class EditorActionService {

    public static final String EDITOR_SOURCE = "EDITOR";

    private static final int MAX_CODE_CHARS = 8000;

    private final UnifiedAgentRuntime runtime;
    private final ProjectContextService projectContextService;
    private final EditorBridge editorBridge;
    private final EventPublisher publisher;

    public EditorActionService(UnifiedAgentRuntime runtime, ProjectContextService projectContextService,
                               EditorBridge editorBridge, EventPublisher publisher) {
        this.runtime = runtime;
        this.projectContextService = projectContextService;
        this.editorBridge = editorBridge;
        this.publisher = publisher;
    }

    public String analyze(String sessionId, String scope) {
        return run(sessionId, scope, "analyze");
    }

    public String optimize(String sessionId, String scope) {
        return run(sessionId, scope, "optimize");
    }

    public String correct(String sessionId, String scope) {
        return run(sessionId, scope, "correct");
    }

    public String getScope() {
        try {
            return editorBridge.getScope();
        } catch (EditorBridgeException ex) {
            return "";
        }
    }

    public void setScope(String scope) {
        try {
            editorBridge.setScope(scope);
        } catch (EditorBridgeException ignored) {
            // best-effort；scope 同时随请求参数传递，不会阻断主链路
        }
    }

    private String run(String sessionId, String scope, String mode) {
        Prepared prepared = prepare(sessionId, scope, mode);
        EditorProjection projection = new EditorProjection(sessionId, null, prepared, mode);
        TaskResult result = runtime.start(
                new StartTask(sessionId, EDITOR_SOURCE, prepared.prompt(), scope, null, null, null, null, true),
                projection);
        if (projection.modelErrorCode != null) {
            throw new ModelUnavailableException(projection.modelErrorCode);
        }
        if (result == null) {
            throw new IllegalStateException("编辑器动作 Runtime 未产生结果");
        }
        if (result.state() == TaskState.FAILED) {
            throw new IllegalStateException(result.content());
        }
        return result.content() == null ? "" : result.content();
    }

    /** 流式执行编辑器动作：meta → delta* → done / error。 */
    public void stream(String sessionId, String scope, String mode, SseSender sender) {
        Prepared prepared = prepare(sessionId, scope, mode);
        EditorProjection projection = new EditorProjection(sessionId, sender, prepared, mode);
        runtime.start(new StartTask(sessionId, EDITOR_SOURCE, prepared.prompt(), scope, null, null, null, null, true),
                projection);
        // 模型不可用时投影已向客户端发送 error 事件；非流式路径由 run() 抛出 ModelUnavailableException。
    }

    private Prepared prepare(String sessionId, String scope, String mode) {
        if (TraceContext.traceId() == null) {
            throw new IllegalStateException("trace context is required for editor actions");
        }
        ProjectContext context = projectContextService.assembleSafely(sessionId, scope);
        String code = resolveCode(context);
        return new Prepared(buildPrompt(mode, scope, context, code));
    }

    private record Prepared(String prompt) {
    }

    private String resolveCode(ProjectContext context) {
        if (context != null && context.selection() != null
                && context.selection().text() != null && !context.selection().text().isBlank()) {
            return truncate(context.selection().text());
        }
        try {
            return truncate(editorBridge.getDocument());
        } catch (EditorBridgeException ex) {
            return "";
        }
    }

    private static String truncate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > MAX_CODE_CHARS ? text.substring(0, MAX_CODE_CHARS) + "\n-- 已截断 --" : text;
    }

    private String buildPrompt(String mode, String scope, ProjectContext context, String code) {
        return PromptRules.editorPrompt(mode, scope, context, code);
    }

    private void publish(String traceId, String sessionId, String turnId, String stage, String method,
                         long durationMs, String result, String errorCode, String inputDigest, String outputDigest,
                         ModelClient.Usage usage) {
        if (publisher == null || traceId == null || turnId == null) {
            return;
        }
        publisher.publish(new TraceEvent(newId(), traceId, sessionId, turnId, stage, method,
                inputDigest, outputDigest, durationMs, result, errorCode,
                usage == null ? null : usage.inputTokens(),
                usage == null ? null : usage.outputTokens(),
                usage == null ? null : usage.totalTokens(),
                usage == null ? null : usage.estimatedCostYuan()));
    }

    private static long elapsedMs(long startedAtNanos) {
        return (System.nanoTime() - startedAtNanos) / 1_000_000L;
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * 把 Runtime 事件投影为旧编辑器事件（meta/delta/done/error）与旧 MODEL_OUTPUT 埋点；
     * 内部 task/scope/model 事件不会泄漏为编辑器可见输出。
     */
    private final class EditorProjection implements ResponseSink {

        private final String sessionId;
        private final SseSender sender;
        private final Prepared prepared;
        private final String mode;
        private final String traceId = TraceContext.traceId();
        private final long startedAt = System.nanoTime();
        private final String inputDigest;

        private String turnId;
        private String modelErrorCode;
        private ModelClient.Usage usage;
        private boolean modelCompleted;

        private EditorProjection(String sessionId, SseSender sender, Prepared prepared, String mode) {
            this.sessionId = sessionId;
            this.sender = sender;
            this.prepared = prepared;
            this.mode = mode;
            this.inputDigest = Digests.sha256Prefix(prepared.prompt());
        }

        @Override
        public boolean emit(String event, Object payload) {
            switch (event) {
                case "meta" -> {
                    Map<?, ?> meta = payload instanceof Map<?, ?> map ? map : Map.of();
                    turnId = meta.get("turnId") == null ? null : String.valueOf(meta.get("turnId"));
                    publishTrace("ASK", "OK", null, null, null, 0L);
                    if (sender != null) {
                        Map<String, Object> metaEvent = new LinkedHashMap<>();
                        metaEvent.put("turnId", turnId);
                        metaEvent.put("mode", mode);
                        sender.send("meta", metaEvent);
                    }
                    return true;
                }
                case "model" -> {
                    Map<?, ?> model = payload instanceof Map<?, ?> map ? map : Map.of();
                    if ("ERROR".equals(String.valueOf(model.get("status")))) {
                        modelErrorCode = model.get("errorCode") == null
                                ? "MODEL_UNAVAILABLE" : String.valueOf(model.get("errorCode"));
                        publishTrace("MODEL_OUTPUT", "ERROR", modelErrorCode, null, null, elapsedMs(startedAt));
                        if (sender != null) {
                            sender.send("error", Map.of("code", modelErrorCode,
                                    "message", "模型暂时不可用: " + modelErrorCode));
                        }
                    } else {
                        modelCompleted = true;
                        usage = model.get("usage") instanceof ModelClient.Usage value ? value : null;
                    }
                    return true;
                }
                case "delta" -> {
                    if (sender == null) {
                        return true;
                    }
                    Map<?, ?> delta = payload instanceof Map<?, ?> map ? map : Map.of();
                    Object text = delta.get("text");
                    return text != null && sender.send("delta", Map.of("text", String.valueOf(text)));
                }
                case "done" -> {
                    TaskResult result = (TaskResult) payload;
                    if (modelErrorCode != null || result.state() == TaskState.FAILED) {
                        return true;
                    }
                    if (modelCompleted) {
                        publishTrace("MODEL_OUTPUT", "OK", null,
                                Digests.sha256Prefix(result.content()), usage, elapsedMs(startedAt));
                    }
                    if (sender != null) {
                        sender.send("done", Map.of("content", result.content() == null ? "" : result.content()));
                    }
                    return true;
                }
                default -> {
                    return true;
                }
            }
        }

        private void publishTrace(String stage, String result, String errorCode, String outputDigest,
                                  ModelClient.Usage modelUsage, long durationMs) {
            publish(traceId, sessionId, turnId, stage, mode, durationMs, result, errorCode,
                    inputDigest, outputDigest, modelUsage);
        }
    }
}
