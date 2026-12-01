package com.dimension.codeassistant.orchestration;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.EditorBridgeException;
import com.dimension.codeassistant.context.ProjectContext;
import com.dimension.codeassistant.context.ProjectContextService;
import com.dimension.codeassistant.gateway.SseSender;
import com.dimension.codeassistant.observability.Digests;
import com.dimension.codeassistant.observability.EventPublisher;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.observability.TraceEvent;
import org.springframework.stereotype.Service;

/**
 * 编辑器选区动作：分析 / 优化 / 纠错。优先作用于当前选中代码，无选区则作用于当前文档全文。
 * 每步落真实埋点（ASK → MODEL_OUTPUT），与聊天链路口径一致。
 */
@Service
public class EditorActionService {

    private static final int MAX_CODE_CHARS = 8000;

    private final ModelClient modelClient;
    private final ProjectContextService projectContextService;
    private final EditorBridge editorBridge;
    private final EventPublisher publisher;

    public EditorActionService(ModelClient modelClient, ProjectContextService projectContextService,
                               EditorBridge editorBridge, EventPublisher publisher) {
        this.modelClient = modelClient;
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
        long startedAt = System.nanoTime();
        ModelClient.Completion completion;
        try {
            completion = modelClient.complete(prepared.prompt());
        } catch (ModelUnavailableException ex) {
            publish(prepared.traceId(), sessionId, prepared.turnId(), "MODEL_OUTPUT", mode, elapsedMs(startedAt), "ERROR",
                    ex.errorCode(), Digests.sha256Prefix(prepared.prompt()), null);
            throw ex;
        }
        String content = completion.content();
        publish(prepared.traceId(), sessionId, prepared.turnId(), "MODEL_OUTPUT", mode, elapsedMs(startedAt), "OK", null,
                Digests.sha256Prefix(prepared.prompt()), Digests.sha256Prefix(content), completion.usage());
        return content;
    }

    /** 流式执行编辑器动作：meta → delta* → done / error。 */
    public void stream(String sessionId, String scope, String mode, SseSender sender) {
        Prepared prepared = prepare(sessionId, scope, mode);
        if (!sender.send("meta", Map.of("turnId", prepared.turnId(), "mode", mode))) {
            return;
        }
        long startedAt = System.nanoTime();
        AtomicBoolean clientGone = new AtomicBoolean(false);
        try {
            ModelClient.Completion completion = modelClient.completeStream(prepared.prompt(), null, delta -> {
                boolean delivered = sender.send("delta", Map.of("text", delta));
                if (!delivered) {
                    clientGone.set(true);
                }
                return delivered;
            });
            String content = completion.content();
            if (clientGone.get()) {
                publish(prepared.traceId(), sessionId, prepared.turnId(), "MODEL_OUTPUT", mode,
                        elapsedMs(startedAt), "ABORTED", "CLIENT_DISCONNECTED",
                        Digests.sha256Prefix(prepared.prompt()), null);
                return;
            }
            publish(prepared.traceId(), sessionId, prepared.turnId(), "MODEL_OUTPUT", mode,
                    elapsedMs(startedAt), "OK", null,
                    Digests.sha256Prefix(prepared.prompt()), Digests.sha256Prefix(content), completion.usage());
            sender.send("done", Map.of("content", content));
        } catch (ModelUnavailableException ex) {
            publish(prepared.traceId(), sessionId, prepared.turnId(), "MODEL_OUTPUT", mode,
                    elapsedMs(startedAt), "ERROR", ex.errorCode(),
                    Digests.sha256Prefix(prepared.prompt()), null);
            String message = ex.getMessage();
            sender.send("error", Map.of("code", ex.errorCode(),
                    "message", message == null || message.isBlank() ? ex.errorCode() : message));
        }
    }

    private Prepared prepare(String sessionId, String scope, String mode) {
        String traceId = TraceContext.traceId();
        if (traceId == null) {
            throw new IllegalStateException("trace context is required for editor actions");
        }
        String turnId = newId();
        ProjectContext context = projectContextService.assembleSafely(sessionId, scope);
        String code = resolveCode(context);
        String prompt = buildPrompt(mode, scope, context, code);
        publish(traceId, sessionId, turnId, "ASK", mode, 0L, "OK", null,
                Digests.sha256Prefix(prompt), null);
        return new Prepared(traceId, turnId, prompt);
    }

    private record Prepared(String traceId, String turnId, String prompt) {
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
        StringBuilder sb = new StringBuilder();
        sb.append("【工程上下文】\n");
        if (scope != null && !scope.isBlank()) {
            sb.append("当前工作范围: ").append(scope).append("\n");
        }
        if (context != null && context.symbols() != null && !context.symbols().isEmpty()) {
            sb.append("工程符号: ");
            for (var symbol : context.symbols()) {
                sb.append(symbol.name()).append("(").append(symbol.type()).append(") ");
            }
            sb.append("\n");
        }
        if (context != null && context.unresolvedSymbols() != null && !context.unresolvedSymbols().isEmpty()) {
            sb.append("悬空引用: ").append(String.join(", ", context.unresolvedSymbols())).append("\n");
        }
        String language = ProjectContext.detectLanguage(code);
        String languageName = "javascript".equals(language) ? "JavaScript" : "Lua";
        sb.append("\n目标代码（").append(languageName).append("）:\n```").append(language)
                .append("\n").append(code == null ? "" : code).append("\n```\n\n");
        switch (mode) {
            case "analyze" -> sb.append("请解读以上 ").append(languageName)
                    .append(" 代码：说明其逻辑、用途、依赖的工程符号，以及潜在问题。不要改写代码。");
            case "optimize" -> sb.append("请优化以上 ").append(languageName)
                    .append(" 代码：给出改进后的完整代码（用 ```").append(language)
                    .append(" 代码块包裹）和优化理由，保持行为等价。");
            case "correct" -> sb.append("请检查以上 ").append(languageName)
                    .append(" 代码的语法、变量、API 调用与逻辑错误：逐条列出问题，给出修复建议，并用 ```")
                    .append(language).append(" 代码块给出修正后的完整代码。");
            default -> sb.append("请处理以上 ").append(languageName).append(" 代码。");
        }
        return sb.toString();
    }

    private void publish(String traceId, String sessionId, String turnId, String stage, String method,
                         long durationMs, String result, String errorCode, String inputDigest, String outputDigest) {
        publish(traceId, sessionId, turnId, stage, method, durationMs, result, errorCode,
                inputDigest, outputDigest, null);
    }

    private void publish(String traceId, String sessionId, String turnId, String stage, String method,
                         long durationMs, String result, String errorCode, String inputDigest, String outputDigest,
                         ModelClient.Usage usage) {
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
}
