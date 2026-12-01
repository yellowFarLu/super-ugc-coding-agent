package com.dimension.codeassistant.orchestration;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import com.dimension.codeassistant.clarify.ClarifyCard;
import com.dimension.codeassistant.clarify.ClarifyDecision;
import com.dimension.codeassistant.clarify.ClarifyService;
import com.dimension.codeassistant.context.ProjectContext;
import com.dimension.codeassistant.context.ProjectContextService;
import com.dimension.codeassistant.gateway.SseSender;
import com.dimension.codeassistant.knowledge.KnowledgeRetrievalService;
import com.dimension.codeassistant.memory.MemoryExtractionService;
import com.dimension.codeassistant.observability.Digests;
import com.dimension.codeassistant.observability.EventPublisher;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.observability.TraceEvent;
import com.dimension.codeassistant.scope.ScopeDecision;
import com.dimension.codeassistant.scope.ScopeGuard;
import com.dimension.codeassistant.session.SessionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 对话主链路：ASK → SCOPE_GUARD（域外拒答）→ CLARIFY（按需中断）→ MODEL_OUTPUT → CODE_BLOCK，每步落真实埋点。
 */
@Service
public class AssistantChatService {

    private final ModelClient modelClient;
    private final EventPublisher publisher;
    private final ClarifyService clarifyService;
    private final SessionService sessionService;
    private final ProjectContextService projectContextService;
    private final ScopeGuard scopeGuard;
    private final MemoryAwarePromptAssembler promptAssembler;
    private final MemoryExtractionService memoryExtractionService;
    private final KnowledgeRetrievalService knowledgeRetrievalService;

    @Autowired
    public AssistantChatService(ModelClient modelClient, EventPublisher publisher, ClarifyService clarifyService,
                                SessionService sessionService, ProjectContextService projectContextService,
                                ScopeGuard scopeGuard, MemoryAwarePromptAssembler promptAssembler,
                                MemoryExtractionService memoryExtractionService,
                                KnowledgeRetrievalService knowledgeRetrievalService) {
        this.modelClient = modelClient;
        this.publisher = publisher;
        this.clarifyService = clarifyService;
        this.sessionService = sessionService;
        this.projectContextService = projectContextService;
        this.scopeGuard = scopeGuard;
        this.promptAssembler = promptAssembler;
        this.memoryExtractionService = memoryExtractionService;
        this.knowledgeRetrievalService = knowledgeRetrievalService;
    }

    public ChatResponse handle(ChatRequest request) {
        String traceId = TraceContext.traceId();
        if (traceId == null) {
            throw new IllegalStateException("trace context is required for chat requests");
        }
        String headerSession = TraceContext.sessionId();
        if (headerSession != null && !headerSession.equals(request.sessionId())) {
            throw new IllegalArgumentException("sessionId in header does not match request body");
        }
        String sessionId = request.sessionId();
        String turnId = newId();
        sessionService.appendMessage(sessionId, "USER", request.message(), request.image());

        publish(traceId, sessionId, turnId, "ASK", "chat", 0L, "OK", null,
                Digests.sha256Prefix(request.message()), null);

        ClarifyDecision clarification = clarifyService.detect(sessionId, request.message());
        if (clarification.needsClarify()) {
            publish(traceId, sessionId, turnId, "CLARIFY", "chat", 0L, "OK", null,
                    Digests.sha256Prefix(request.message()), null);
            String clarifyContent = String.join("\n", clarification.questions());
            sessionService.appendMessage(sessionId, "ASSISTANT", clarifyContent);
            return new ChatResponse(
                    turnId,
                    clarifyContent,
                    List.of(),
                    new ClarifyCard(sessionId, turnId, clarification.questions(),
                            clarification.missingElements(), false));
        }
        if (clarification.fallback()) {
            publish(traceId, sessionId, turnId, "CLARIFY", "chat", 0L, "FALLBACK", null,
                    Digests.sha256Prefix(request.message()), null);
        }
        String enrichedRequirement = clarification.resolvedMessage().equals(request.message())
                ? null : clarification.resolvedMessage();
        ChatRequest effectiveRequest = new ChatRequest(
                sessionId, clarification.resolvedMessage(), request.scope(), request.image());
        if (enrichedRequirement != null) {
            publish(traceId, sessionId, turnId, "REQUIREMENT_ENRICHED", "chat", 0L, "OK", null,
                    Digests.sha256Prefix(request.message()), Digests.sha256Prefix(enrichedRequirement));
        }
        if (guard(effectiveRequest, traceId, sessionId, turnId).outOfScope()) {
            sessionService.appendMessage(sessionId, "ASSISTANT", ScopeGuard.REFUSAL);
            return new ChatResponse(turnId, ScopeGuard.REFUSAL, List.of());
        }

        KnowledgeRetrievalService.Retrieval knowledge = retrieveKnowledge(
                effectiveRequest, traceId, sessionId, turnId, null);
        long startedAt = System.nanoTime();
        ModelClient.Completion completion;
        ProjectContext context = projectContextService.assembleSafely(sessionId, request.scope());
        String systemRules = chatSystemRules(effectiveRequest, context);
        String contextFragment = context == null ? null : context.toPromptFragment(effectiveRequest.scope());
        String prompt = promptAssembler.assemble(new PromptAssemblyInput(
                sessionId, systemRules, contextFragment, knowledge.promptFragment(), effectiveRequest.message()));
        try {
            completion = modelClient.complete(prompt, effectiveRequest.image());
        } catch (ModelUnavailableException ex) {
            publish(traceId, sessionId, turnId, "MODEL_OUTPUT", "chat", elapsedMs(startedAt), "ERROR",
                    ex.errorCode(), Digests.sha256Prefix(request.message()), null);
            throw ex;
        }
        String content = completion.content();
        publish(traceId, sessionId, turnId, "MODEL_OUTPUT", "chat", elapsedMs(startedAt), "OK", null,
                Digests.sha256Prefix(request.message()), Digests.sha256Prefix(content), completion.usage());

        List<String> codeBlocks = CodeBlockExtractor.extract(content);
        for (String block : codeBlocks) {
            publish(traceId, sessionId, turnId, "CODE_BLOCK", "chat", 0L, "OK", null, null,
                    Digests.sha256Prefix(block));
        }
        sessionService.appendMessage(sessionId, "ASSISTANT", content);
        memoryExtractionService.enqueue(sessionId, turnId, request.message(), content);
        return new ChatResponse(turnId, content, codeBlocks, null, enrichedRequirement);
    }

    /**
     * 流式对话：事件协议 meta → delta* →（clarify）→ done，异常时 error。
     * 落库时机与同步链路一致：用户消息先落，助手消息在模型完整返回后落一次（中途断连不落半截回答）。
     */
    public void stream(ChatRequest request, SseSender sender) {
        String traceId = TraceContext.traceId();
        if (traceId == null) {
            throw new IllegalStateException("trace context is required for chat requests");
        }
        String headerSession = TraceContext.sessionId();
        if (headerSession != null && !headerSession.equals(request.sessionId())) {
            sender.send("error", Map.of("code", "INVALID_REQUEST",
                    "message", "sessionId in header does not match request body"));
            return;
        }
        String sessionId = request.sessionId();
        String turnId = newId();
        if (!sender.send("meta", Map.of("turnId", turnId, "sessionId", sessionId))) {
            return; // 客户端已断开，无需再消耗模型
        }
        sessionService.appendMessage(sessionId, "USER", request.message(), request.image());
        publish(traceId, sessionId, turnId, "ASK", "chat", 0L, "OK", null,
                Digests.sha256Prefix(request.message()), null);

        ClarifyDecision clarification = clarifyService.detect(sessionId, request.message());
        if (clarification.needsClarify()) {
            publish(traceId, sessionId, turnId, "CLARIFY", "chat", 0L, "OK", null,
                    Digests.sha256Prefix(request.message()), null);
            String clarifyContent = String.join("\n", clarification.questions());
            sessionService.appendMessage(sessionId, "ASSISTANT", clarifyContent);
            ChatResponse response = new ChatResponse(
                    turnId,
                    clarifyContent,
                    List.of(),
                    new ClarifyCard(sessionId, turnId, clarification.questions(),
                            clarification.missingElements(), false));
            sender.send("delta", Map.of("text", clarifyContent));
            sender.send("clarify", response.clarify());
            sender.send("done", response);
            return;
        }
        if (clarification.fallback()) {
            publish(traceId, sessionId, turnId, "CLARIFY", "chat", 0L, "FALLBACK", null,
                    Digests.sha256Prefix(request.message()), null);
        }
        String enrichedRequirement = clarification.resolvedMessage().equals(request.message())
                ? null : clarification.resolvedMessage();
        ChatRequest effectiveRequest = new ChatRequest(
                sessionId, clarification.resolvedMessage(), request.scope(), request.image());
        if (enrichedRequirement != null) {
            publish(traceId, sessionId, turnId, "REQUIREMENT_ENRICHED", "chat", 0L, "OK", null,
                    Digests.sha256Prefix(request.message()), Digests.sha256Prefix(enrichedRequirement));
        }
        if (guard(effectiveRequest, traceId, sessionId, turnId).outOfScope()) {
            sessionService.appendMessage(sessionId, "ASSISTANT", ScopeGuard.REFUSAL);
            if (sender.send("delta", Map.of("text", ScopeGuard.REFUSAL))) {
                sender.send("done", new ChatResponse(turnId, ScopeGuard.REFUSAL, List.of()));
            }
            return;
        }

        KnowledgeRetrievalService.Retrieval knowledge = retrieveKnowledge(
                effectiveRequest, traceId, sessionId, turnId, sender);
        if ("ABORTED".equals(knowledge.status())) {
            return;
        }
        ProjectContext context = projectContextService.assembleSafely(sessionId, request.scope());
        String systemRules = chatSystemRules(effectiveRequest, context);
        String contextFragment = context == null ? null : context.toPromptFragment(effectiveRequest.scope());
        String prompt = promptAssembler.assemble(new PromptAssemblyInput(
                sessionId, systemRules, contextFragment, knowledge.promptFragment(), effectiveRequest.message()));
        long startedAt = System.nanoTime();
        AtomicBoolean clientGone = new AtomicBoolean(false);
        try {
            ModelClient.Completion completion = modelClient.completeStream(prompt, request.image(), delta -> {
                boolean delivered = sender.send("delta", Map.of("text", delta));
                if (!delivered) {
                    clientGone.set(true);
                }
                return delivered;
            });
            String content = completion.content();
            if (clientGone.get()) {
                publish(traceId, sessionId, turnId, "MODEL_OUTPUT", "chat", elapsedMs(startedAt), "ABORTED",
                        "CLIENT_DISCONNECTED", Digests.sha256Prefix(request.message()), null);
                return;
            }
            publish(traceId, sessionId, turnId, "MODEL_OUTPUT", "chat", elapsedMs(startedAt), "OK", null,
                    Digests.sha256Prefix(request.message()), Digests.sha256Prefix(content), completion.usage());

            List<String> codeBlocks = CodeBlockExtractor.extract(content);
            for (String block : codeBlocks) {
                publish(traceId, sessionId, turnId, "CODE_BLOCK", "chat", 0L, "OK", null, null,
                        Digests.sha256Prefix(block));
            }
            sessionService.appendMessage(sessionId, "ASSISTANT", content);
            memoryExtractionService.enqueue(sessionId, turnId, request.message(), content);
            sender.send("done", new ChatResponse(turnId, content, codeBlocks, null, enrichedRequirement));
        } catch (ModelUnavailableException ex) {
            publish(traceId, sessionId, turnId, "MODEL_OUTPUT", "chat", elapsedMs(startedAt), "ERROR",
                    ex.errorCode(), Digests.sha256Prefix(request.message()), null);
            sender.send("error", Map.of("code", ex.errorCode(), "message", errorMessage(ex)));
        }
    }

    private KnowledgeRetrievalService.Retrieval retrieveKnowledge(
            ChatRequest request, String traceId, String sessionId, String turnId, SseSender sender) {
        if (knowledgeRetrievalService == null || !knowledgeRetrievalService.shouldRetrieve(request.message())) {
            return KnowledgeRetrievalService.Retrieval.notRequired();
        }
        if (sender != null && !sender.send("knowledge", Map.of("status", "searching"))) {
            return new KnowledgeRetrievalService.Retrieval("ABORTED", null, "");
        }
        long startedAt = System.nanoTime();
        KnowledgeRetrievalService.Retrieval retrieval = knowledgeRetrievalService.retrieve(
                request.message(), sessionService.userId(sessionId));
        String result = switch (retrieval.status()) {
            case "COMPLETED" -> "OK";
            case "BLOCKED" -> "BLOCK";
            default -> "DEGRADED";
        };
        publish(traceId, sessionId, turnId, "KNOWLEDGE_SEARCH", "knowledge_search", elapsedMs(startedAt), result,
                "OK".equals(result) ? null : retrieval.status(), Digests.sha256Prefix(request.message()),
                Digests.sha256Prefix(retrieval.promptFragment()));
        if (sender != null) {
            boolean completed = "COMPLETED".equals(retrieval.status());
            Map<String, Object> event = completed
                    ? Map.of("status", "completed", "count", retrieval.count())
                    : Map.of("status", "degraded", "count", 0, "message",
                    "BLOCKED".equals(retrieval.status())
                            ? "未获得知识检索权限，本次未使用知识文档"
                            : "知识检索暂时失败，本次未使用知识文档");
            if (!sender.send("knowledge", event)) {
                return new KnowledgeRetrievalService.Retrieval("ABORTED", null, "");
            }
        }
        return retrieval;
    }

    private static String errorMessage(ModelUnavailableException ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.errorCode() : message;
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

    private ScopeDecision guard(ChatRequest request, String traceId, String sessionId, String turnId) {
        long startedAt = System.nanoTime();
        ScopeDecision decision = scopeGuard.evaluate(request.message());
        String result = decision.outOfScope() ? "BLOCK" : decision.degraded() ? "DEGRADED" : "OK";
        publish(traceId, sessionId, turnId, "SCOPE_GUARD", "chat", elapsedMs(startedAt), result,
                decision.reason(), Digests.sha256Prefix(request.message()), null);
        return decision;
    }

    /**
     * 区块 1：系统规则与安全边界（产品身份 + 语言约束）。记忆与上下文由 MemoryAwarePromptAssembler 注入。
     */
    static String chatSystemRules(ChatRequest request, ProjectContext context) {
        StringBuilder rules = new StringBuilder("""
                【产品身份】
                你是易次元 JavaScript 编程助手，默认使用 JavaScript 术语、代码块与运行时语境。
                默认脚本语言: JavaScript；没有选中代码时也必须保持 JavaScript 语境。
                script.lua 只是历史文件名，不代表当前语言，不得据此声称默认使用或切换到 Lua。
                仅在用户明确要求 Lua 或当前代码确为 Lua 时使用 Lua 语境；不要根据历史文件名推断代码语言。
                不要猜测 ac 等工程 API 的全称或所属引擎，只依据已提供的代码和符号说明。

                """);
        String selectedCode = context == null || context.selection() == null
                ? "" : context.selection().text();
        boolean luaContext = request.message().toLowerCase().contains("lua")
                || (selectedCode != null && !selectedCode.isBlank()
                && "lua".equals(ProjectContext.detectLanguage(selectedCode)));
        if (!luaContext) {
            rules.append("本回答不得提及 Lua，也不得虚构 JavaScript 与 Lua 的桥接关系。\n\n");
        }
        return rules.toString();
    }

    private static long elapsedMs(long startedAtNanos) {
        return (System.nanoTime() - startedAtNanos) / 1_000_000L;
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
