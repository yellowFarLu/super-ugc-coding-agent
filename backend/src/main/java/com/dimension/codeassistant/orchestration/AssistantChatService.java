package com.dimension.codeassistant.orchestration;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import com.dimension.codeassistant.agent.runtime.AnswerQuestion;
import com.dimension.codeassistant.agent.runtime.ChatResponseProjector;
import com.dimension.codeassistant.agent.runtime.ResponseSink;
import com.dimension.codeassistant.agent.runtime.StartTask;
import com.dimension.codeassistant.agent.runtime.TaskResult;
import com.dimension.codeassistant.agent.runtime.UnifiedAgentRuntime;
import com.dimension.codeassistant.agent.task.AgentTask;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.agent.task.WaitReason;
import com.dimension.codeassistant.clarify.ClarifyCard;
import com.dimension.codeassistant.clarify.ClarifyService;
import com.dimension.codeassistant.context.ProjectContext;
import com.dimension.codeassistant.context.ProjectContextService;
import com.dimension.codeassistant.gateway.SseSender;
import com.dimension.codeassistant.observability.Digests;
import com.dimension.codeassistant.observability.EventPublisher;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.observability.TraceEvent;
import com.dimension.codeassistant.scope.ScopeGuard;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionRepository;
import com.dimension.codeassistant.session.SessionService;
import com.dimension.codeassistant.taskplan.TaskState;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 旧 /api/chat 兼容层：不再自行编排 Clarify/Knowledge/Model，
 * 而是把请求路由为 Runtime 的 start/answer，并用 {@link ChatResponseProjector} 投影旧响应与旧事件。
 */
@Service
public class AssistantChatService {

    private static final String CHAT_SOURCE = "CHAT";
    private static final String ANONYMOUS_USER_PREFIX = "anonymous-";

    private final UnifiedAgentRuntime runtime;
    private final AgentTaskStore taskStore;
    private final EventPublisher publisher;
    private final SessionRepository sessionRepository;
    private final ProjectContextService projectContextService;
    private final ChatResponseProjector projector = new ChatResponseProjector();

    @Autowired
    public AssistantChatService(UnifiedAgentRuntime runtime, AgentTaskStore taskStore, EventPublisher publisher,
                                SessionRepository sessionRepository,
                                ProjectContextService projectContextService) {
        this.runtime = runtime;
        this.taskStore = taskStore;
        this.publisher = publisher;
        this.sessionRepository = sessionRepository;
        this.projectContextService = projectContextService;
    }

    /** 仅用于提示词规则单元测试。 */
    AssistantChatService(ModelClient modelClient, EventPublisher publisher, ClarifyService clarifyService,
                         SessionService sessionService, ProjectContextService projectContextService,
                         ScopeGuard scopeGuard) {
        this.runtime = null;
        this.taskStore = null;
        this.publisher = publisher;
        this.sessionRepository = null;
        this.projectContextService = projectContextService;
    }

    public ChatResponse handle(ChatRequest request) {
        String traceId = requireTrace();
        validateSessionHeader(request);
        ensureSession(request.sessionId());
        LegacyProjection projection = new LegacyProjection(traceId, request.sessionId(), request.message(),
                null, publisher);
        TaskResult result = dispatch(request, projection);
        if (projection.modelErrorCode != null) {
            throw new ModelUnavailableException(projection.modelErrorCode);
        }
        if (result == null) {
            throw new IllegalStateException("对话 Runtime 未产生结果");
        }
        if (result.state() == TaskState.FAILED) {
            throw new IllegalStateException(result.content());
        }
        return projector.project(result);
    }

    /**
     * 流式兼容：只转发旧事件（meta/knowledge/delta/clarify/document/permission/done），内部 task/scope/model 不暴露。
     */
    public void stream(ChatRequest request, SseSender sender) {
        String traceId = requireTrace();
        validateSessionHeader(request);
        ensureSession(request.sessionId());
        LegacyProjection projection = new LegacyProjection(traceId, request.sessionId(), request.message(),
                sender, publisher);
        TaskResult result = dispatch(request, projection);
        if (projection.modelErrorCode != null) {
            throw new ModelUnavailableException(projection.modelErrorCode);
        }
        if (result != null && result.state() == TaskState.FAILED) {
            throw new IllegalStateException(result.content());
        }
    }

    private TaskResult dispatch(ChatRequest request, ResponseSink sink) {
        String projectContext = projectContext(request);
        IllegalStateException conflict = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            AgentTask active = attempt == 0
                    ? taskStore.findActive(request.sessionId()).orElse(null)
                    : taskStore.withSessionLock(request.sessionId(),
                            () -> taskStore.findActive(request.sessionId()).orElse(null));
            if (active != null) {
                return routeActive(active, request, sink, projectContext);
            }
            try {
                return runtime.start(new StartTask(request.sessionId(), CHAT_SOURCE, request.message(),
                        request.scope(), request.image(), null, projectContext), sink);
            } catch (IllegalStateException ex) {
                if (!isActiveTaskConflict(ex)) {
                    throw ex;
                }
                if (attempt == 1) {
                    throw new ChatRequestException("TASK_CONFLICT", "任务并发启动冲突，请稍后再试");
                }
                conflict = ex;
            }
        }
        throw new ChatRequestException("TASK_CONFLICT",
                conflict == null ? "任务状态冲突" : conflict.getMessage());
    }

    private TaskResult routeActive(AgentTask active, ChatRequest request, ResponseSink sink,
                                   String projectContext) {
        if (active.state() == TaskState.WAITING_CONFIRM
                && (active.waitReason() == WaitReason.QUESTION || active.waitReason() == WaitReason.DOCUMENT)) {
            return runtime.answer(new AnswerQuestion(active.taskId(), request.sessionId(), request.message(),
                    projectContext), sink);
        }
        if (active.state() == TaskState.SUSPENDED) {
            throw new ChatRequestException("TASK_SUSPENDED", "任务已挂起，请先恢复任务后再发送消息");
        }
        if (active.state() == TaskState.WAITING_CONFIRM && active.waitReason() == WaitReason.PERMISSION) {
            throw new ChatRequestException("TASK_WAITING_PERMISSION", "任务正在等待权限确认，请使用确认接口");
        }
        if (active.state() == TaskState.RUNNING || active.state() == TaskState.PENDING) {
            throw new ChatRequestException("TASK_RUNNING", "任务正在执行，请稍后再试");
        }
        throw new ChatRequestException("TASK_ACTIVE", "会话存在未完成任务");
    }

    private static boolean isActiveTaskConflict(IllegalStateException ex) {
        String message = ex.getMessage();
        return message != null && message.contains("active task already exists");
    }

    private String projectContext(ChatRequest request) {
        if (projectContextService == null) {
            return null;
        }
        ProjectContext context = projectContextService.assembleSafely(request.sessionId(), request.scope());
        return context == null ? null : context.toPromptFragment(request.scope());
    }

    private String requireTrace() {
        String traceId = TraceContext.traceId();
        if (traceId == null) {
            throw new IllegalStateException("trace context is required for chat requests");
        }
        return traceId;
    }

    private void validateSessionHeader(ChatRequest request) {
        String headerSession = TraceContext.sessionId();
        if (headerSession != null && !headerSession.equals(request.sessionId())) {
            throw new ChatRequestException("INVALID_REQUEST", "sessionId in header does not match request body");
        }
    }

    private void ensureSession(String sessionId) {
        if (sessionRepository == null || sessionRepository.find(sessionId).isPresent()) {
            return;
        }
        try {
            sessionRepository.insert(new SessionRecord(sessionId, anonymousUserId(sessionId),
                    "临时会话", "ACTIVE", Instant.now(), Instant.now()));
        } catch (DuplicateKeyException ignored) {
            // 并发创建时另一请求已写入，继续使用既有会话。
        }
    }

    /** sessionId 可能接近列宽上限；派生 user_id 必须稳定且不超过 VARCHAR(64)。 */
    static String anonymousUserId(String sessionId) {
        String digest = Digests.sha256Prefix(sessionId);
        String prefix = sessionId.length() > 45 ? sessionId.substring(0, 45) : sessionId;
        return ANONYMOUS_USER_PREFIX + prefix + "-" + digest.substring(0, 8);
    }

    // 保留：PromptLanguageTest 通过反射调用该方法验证 PromptRules.chatPrompt 的语言规则。
    private String buildPrompt(ChatRequest request, ProjectContext context) {
        return PromptRules.chatPrompt(request.message(), context, request.scope(), null, null);
    }

    /**
     * 把 Runtime 事件投影为旧 TraceEvent 与旧 SSE；内部 MEMORY/TOOL 等事件不会产生旧埋点。
     */
    private final class LegacyProjection implements ResponseSink {

        private final String traceId;
        private final String sessionId;
        private final SseSender sender;
        private final EventPublisher publisher;
        private final String inputDigest;
        private final AtomicBoolean clientGone = new AtomicBoolean(false);

        private String turnId;
        private String modelErrorCode;
        private ModelClient.Usage modelUsage;
        private boolean modelCompleted;
        private TaskResult result;

        private LegacyProjection(String traceId, String sessionId, String requestMessage, SseSender sender,
                                 EventPublisher publisher) {
            this.traceId = traceId;
            this.sessionId = sessionId;
            this.sender = sender;
            this.publisher = publisher;
            this.inputDigest = Digests.sha256Prefix(requestMessage);
        }

        @Override
        public boolean emit(String event, Object payload) {
            if (clientGone.get()) {
                return false;
            }
            switch (event) {
                case "meta" -> {
                    Map<?, ?> meta = payload instanceof Map<?, ?> map ? map : Map.of();
                    turnId = meta.get("turnId") == null ? null : String.valueOf(meta.get("turnId"));
                    publish("ASK", "OK", null, null, null);
                    return forward(event, payload);
                }
                case "scope" -> {
                    Map<?, ?> scope = payload instanceof Map<?, ?> map ? map : Map.of();
                    boolean outOfScope = Boolean.TRUE.equals(scope.get("outOfScope"));
                    boolean degraded = Boolean.TRUE.equals(scope.get("degraded"));
                    String resultValue = outOfScope ? "BLOCK" : degraded ? "DEGRADED" : "OK";
                    publish("SCOPE_GUARD", resultValue,
                            scope.get("reason") == null ? null : String.valueOf(scope.get("reason")), null, null);
                    return true;
                }
                case "knowledge" -> {
                    Map<?, ?> knowledge = payload instanceof Map<?, ?> map ? map : Map.of();
                    String status = String.valueOf(knowledge.get("status"));
                    if ("searching".equals(status)) {
                        return forward(event, payload);
                    }
                    String resultValue = "completed".equals(status) ? "OK" : "DEGRADED";
                    publish("KNOWLEDGE_SEARCH", resultValue, "completed".equals(status) ? null : resultValue,
                            null, null);
                    return forward(event, payload);
                }
                case "model" -> {
                    Map<?, ?> model = payload instanceof Map<?, ?> map ? map : Map.of();
                    if ("ERROR".equals(String.valueOf(model.get("status")))) {
                        modelErrorCode = model.get("errorCode") == null
                                ? "MODEL_UNAVAILABLE" : String.valueOf(model.get("errorCode"));
                        publish("MODEL_OUTPUT", "ERROR", modelErrorCode, null, null);
                    } else {
                        modelCompleted = true;
                        modelUsage = model.get("usage") instanceof ModelClient.Usage usage ? usage : null;
                    }
                    return true;
                }
                case "clarify" -> {
                    publish("CLARIFY", "OK", null, null, null);
                    if (sender != null) {
                        ClarifyCard card = (ClarifyCard) payload;
                        String question = card.questions().isEmpty() ? "" : String.join("\n", card.questions());
                        send("delta", Map.of("text", question));
                        send("clarify", card);
                    }
                    return true;
                }
                case "delta", "document", "permission", "error" -> {
                    return forward(event, payload);
                }
                case "task" -> {
                    return true;
                }
                case "done" -> {
                    result = (TaskResult) payload;
                    if (modelErrorCode != null || result.state() == TaskState.FAILED) {
                        return true;
                    }
                    if (modelCompleted) {
                        publish("MODEL_OUTPUT", "OK", null,
                                Digests.sha256Prefix(result.content()), modelUsage);
                        for (String block : result.codeBlocks()) {
                            publish("CODE_BLOCK", "OK", null, Digests.sha256Prefix(block), null);
                        }
                    }
                    if (sender != null) {
                        return forward("done", projector.project(result));
                    }
                    return true;
                }
                default -> {
                    return true;
                }
            }
        }

        private boolean forward(String event, Object payload) {
            return sender == null || send(event, payload);
        }

        private boolean send(String event, Object payload) {
            boolean sent = sender.send(event, payload);
            if (!sent) {
                clientGone.set(true);
            }
            return sent;
        }

        private void publish(String stage, String result, String errorCode, String outputDigest,
                             ModelClient.Usage usage) {
            if (publisher == null || turnId == null) {
                return;
            }
            publisher.publish(new TraceEvent(newId(), traceId, sessionId, turnId, stage, "chat",
                    inputDigest, outputDigest, 0L, result, errorCode,
                    usage == null ? null : usage.inputTokens(),
                    usage == null ? null : usage.outputTokens(),
                    usage == null ? null : usage.totalTokens(),
                    usage == null ? null : usage.estimatedCostYuan()));
        }
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
