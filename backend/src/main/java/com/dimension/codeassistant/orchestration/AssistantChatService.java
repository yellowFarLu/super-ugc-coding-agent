package com.dimension.codeassistant.orchestration;

import java.util.List;
import java.util.UUID;

import com.dimension.codeassistant.clarify.ClarifyCard;
import com.dimension.codeassistant.clarify.ClarifyDecision;
import com.dimension.codeassistant.clarify.ClarifyService;
import com.dimension.codeassistant.observability.Digests;
import com.dimension.codeassistant.observability.EventPublisher;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.observability.TraceEvent;
import com.dimension.codeassistant.session.SessionService;
import org.springframework.stereotype.Service;

/**
 * 对话主链路：ASK → CLARIFY（按需中断）→ MODEL_OUTPUT → CODE_BLOCK，每步落真实埋点。
 */
@Service
public class AssistantChatService {

    private final ModelClient modelClient;
    private final EventPublisher publisher;
    private final ClarifyService clarifyService;
    private final SessionService sessionService;

    public AssistantChatService(ModelClient modelClient, EventPublisher publisher, ClarifyService clarifyService,
                                SessionService sessionService) {
        this.modelClient = modelClient;
        this.publisher = publisher;
        this.clarifyService = clarifyService;
        this.sessionService = sessionService;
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
        sessionService.appendMessage(sessionId, "USER", request.message());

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

        long startedAt = System.nanoTime();
        String content;
        try {
            content = modelClient.complete(request.message());
        } catch (ModelUnavailableException ex) {
            publish(traceId, sessionId, turnId, "MODEL_OUTPUT", "chat", elapsedMs(startedAt), "ERROR",
                    ex.errorCode(), Digests.sha256Prefix(request.message()), null);
            throw ex;
        }
        publish(traceId, sessionId, turnId, "MODEL_OUTPUT", "chat", elapsedMs(startedAt), "OK", null,
                Digests.sha256Prefix(request.message()), Digests.sha256Prefix(content));

        List<String> codeBlocks = CodeBlockExtractor.extract(content);
        for (String block : codeBlocks) {
            publish(traceId, sessionId, turnId, "CODE_BLOCK", "chat", 0L, "OK", null, null,
                    Digests.sha256Prefix(block));
        }
        sessionService.appendMessage(sessionId, "ASSISTANT", content);
        return new ChatResponse(turnId, content, codeBlocks);
    }

    private void publish(String traceId, String sessionId, String turnId, String stage, String method,
                         long durationMs, String result, String errorCode, String inputDigest, String outputDigest) {
        publisher.publish(new TraceEvent(newId(), traceId, sessionId, turnId, stage, method,
                inputDigest, outputDigest, durationMs, result, errorCode));
    }

    private static long elapsedMs(long startedAtNanos) {
        return (System.nanoTime() - startedAtNanos) / 1_000_000L;
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
