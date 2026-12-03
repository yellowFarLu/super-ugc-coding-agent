package com.dimension.codeassistant.gateway;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.agent.runtime.AnswerQuestion;
import com.dimension.codeassistant.agent.runtime.CancelTask;
import com.dimension.codeassistant.agent.runtime.ConfirmDocument;
import com.dimension.codeassistant.agent.runtime.ConfirmPermission;
import com.dimension.codeassistant.agent.runtime.ExecutionFencedException;
import com.dimension.codeassistant.agent.runtime.ResumeTask;
import com.dimension.codeassistant.agent.runtime.ResponseSink;
import com.dimension.codeassistant.agent.runtime.TaskResult;
import com.dimension.codeassistant.agent.runtime.UnifiedAgentRuntime;
import com.dimension.codeassistant.agent.task.AgentTask;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.agent.task.ProductDocumentService;
import com.dimension.codeassistant.orchestration.ModelUnavailableException;
import com.dimension.codeassistant.session.SessionRepository;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 统一 Agent 任务的用户动作入口。用户身份只从服务端会话/任务记录解析，请求体不得声明任务归属。
 * 同步响应与 SSE 都是同一任务事件流的投影。
 */
@RestController
@RequestMapping("/api/agent/tasks")
public class AgentTaskController {

    private final UnifiedAgentRuntime runtime;
    private final AgentTaskStore taskStore;
    private final SessionRepository sessionRepository;
    private final SseStreams sseStreams;

    public AgentTaskController(UnifiedAgentRuntime runtime, AgentTaskStore taskStore,
                               SessionRepository sessionRepository, SseStreams sseStreams) {
        this.runtime = runtime;
        this.taskStore = taskStore;
        this.sessionRepository = sessionRepository;
        this.sseStreams = sseStreams;
    }

    public record AnswerRequest(String sessionId, String answer) {
    }

    public record DocumentConfirmationRequest(String sessionId, Integer documentVersion) {
    }

    public record PermissionConfirmationRequest(String sessionId, String stepId) {
    }

    public record SessionActionRequest(String sessionId) {
    }

    @PostMapping("/{taskId}/answer")
    public ResponseEntity<?> answer(@PathVariable String taskId, @RequestBody(required = false) AnswerRequest request) {
        String sessionId = requireSession(request == null ? null : request.sessionId());
        requireText(request.answer(), "answer");
        requireOwnedTask(taskId, sessionId);
        EventBuffer events = new EventBuffer();
        TaskResult result = runtime.answer(new AnswerQuestion(taskId, sessionId, request.answer()), events);
        return ResponseEntity.ok(project(result, events));
    }

    @PostMapping(value = "/{taskId}/answer/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter answerStream(@PathVariable String taskId,
                                   @RequestBody(required = false) AnswerRequest request) {
        String sessionId = requireSession(request == null ? null : request.sessionId());
        requireText(request.answer(), "answer");
        requireOwnedTask(taskId, sessionId);
        return sseStreams.start(sender -> runtime.answer(
                new AnswerQuestion(taskId, sessionId, request.answer()), sender::send));
    }

    @PostMapping("/{taskId}/document-confirmation")
    public ResponseEntity<?> confirmDocument(@PathVariable String taskId,
                                             @RequestBody(required = false) DocumentConfirmationRequest request) {
        String sessionId = requireSession(request == null ? null : request.sessionId());
        if (request.documentVersion() == null) {
            throw new IllegalArgumentException("documentVersion must not be null");
        }
        requireOwnedTask(taskId, sessionId);
        EventBuffer events = new EventBuffer();
        TaskResult result = runtime.confirmDocument(
                new ConfirmDocument(taskId, sessionId, request.documentVersion()), events);
        return ResponseEntity.ok(project(result, events));
    }

    @PostMapping(value = "/{taskId}/document-confirmation/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter confirmDocumentStream(@PathVariable String taskId,
                                            @RequestBody(required = false) DocumentConfirmationRequest request) {
        String sessionId = requireSession(request == null ? null : request.sessionId());
        if (request.documentVersion() == null) {
            throw new IllegalArgumentException("documentVersion must not be null");
        }
        requireOwnedTask(taskId, sessionId);
        return sseStreams.start(sender -> runtime.confirmDocument(
                new ConfirmDocument(taskId, sessionId, request.documentVersion()), sender::send));
    }

    @PostMapping("/{taskId}/permission-confirmation")
    public ResponseEntity<?> confirmPermission(@PathVariable String taskId,
                                               @RequestBody(required = false) PermissionConfirmationRequest request) {
        String sessionId = requireSession(request == null ? null : request.sessionId());
        requireText(request.stepId(), "stepId");
        requireOwnedTask(taskId, sessionId);
        EventBuffer events = new EventBuffer();
        TaskResult result = runtime.confirmPermission(
                new ConfirmPermission(taskId, sessionId, request.stepId()), events);
        return ResponseEntity.ok(project(result, events));
    }

    @PostMapping(value = "/{taskId}/permission-confirmation/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter confirmPermissionStream(@PathVariable String taskId,
                                              @RequestBody(required = false) PermissionConfirmationRequest request) {
        String sessionId = requireSession(request == null ? null : request.sessionId());
        requireText(request.stepId(), "stepId");
        requireOwnedTask(taskId, sessionId);
        return sseStreams.start(sender -> runtime.confirmPermission(
                new ConfirmPermission(taskId, sessionId, request.stepId()), sender::send));
    }

    @PostMapping("/{taskId}/resume")
    public ResponseEntity<?> resume(@PathVariable String taskId,
                                    @RequestBody(required = false) SessionActionRequest request) {
        String sessionId = requireSession(request == null ? null : request.sessionId());
        requireOwnedTask(taskId, sessionId);
        EventBuffer events = new EventBuffer();
        TaskResult result = runtime.resume(new ResumeTask(taskId, sessionId), events);
        return ResponseEntity.ok(project(result, events));
    }

    @PostMapping(value = "/{taskId}/resume/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter resumeStream(@PathVariable String taskId,
                                   @RequestBody(required = false) SessionActionRequest request) {
        String sessionId = requireSession(request == null ? null : request.sessionId());
        requireOwnedTask(taskId, sessionId);
        return sseStreams.start(sender -> runtime.resume(new ResumeTask(taskId, sessionId), sender::send));
    }

    @PostMapping("/{taskId}/cancel")
    public ResponseEntity<?> cancel(@PathVariable String taskId,
                                    @RequestBody(required = false) SessionActionRequest request) {
        String sessionId = requireSession(request == null ? null : request.sessionId());
        requireOwnedTask(taskId, sessionId);
        var cancelled = runtime.cancel(new CancelTask(taskId, sessionId));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskId", cancelled.taskId());
        body.put("state", cancelled.state());
        body.put("waitReason", cancelled.waitReason());
        body.put("task", cancelled);
        return ResponseEntity.ok(body);
    }

    @GetMapping("/active")
    public ResponseEntity<?> active(@RequestParam(required = false) String sessionId) {
        String resolved = requireSession(sessionId);
        sessionRepository.find(resolved)
                .orElseThrow(() -> new IllegalArgumentException("session not found: " + resolved));
        return ResponseEntity.ok(taskStore.currentView(resolved).orElse(null));
    }

    private static Map<String, Object> project(TaskResult result, EventBuffer events) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskId", result.taskId());
        body.put("turnId", result.turnId());
        body.put("state", result.state());
        body.put("waitReason", result.waitReason());
        body.put("content", result.content());
        body.put("codeBlocks", result.codeBlocks());
        body.put("clarify", result.clarify());
        body.put("task", result.taskView());
        body.put("events", events.events());
        return body;
    }

    private static String requireSession(String sessionId) {
        requireText(sessionId, "sessionId");
        return sessionId;
    }

    private AgentTask requireOwnedTask(String taskId, String sessionId) {
        sessionRepository.find(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("session not found: " + sessionId));
        AgentTask task = taskStore.getOwned(taskId, sessionId);
        if (task == null) {
            throw new ProductDocumentService.TaskNotOwnedException(
                    "任务不存在或不属于当前会话: " + taskId);
        }
        return task;
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    @ExceptionHandler(ProductDocumentService.TaskNotOwnedException.class)
    public ResponseEntity<Map<String, String>> handleNotOwned(ProductDocumentService.TaskNotOwnedException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "TASK_NOT_OWNED", "message", ex.getMessage()));
    }

    @ExceptionHandler(ProductDocumentService.DocumentVersionConflictException.class)
    public ResponseEntity<Map<String, String>> handleVersionConflict(
            ProductDocumentService.DocumentVersionConflictException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", "DOCUMENT_VERSION_CONFLICT", "message", ex.getMessage()));
    }

    @ExceptionHandler(ProductDocumentService.DocumentNotConfirmedException.class)
    public ResponseEntity<Map<String, String>> handleNotConfirmed(
            ProductDocumentService.DocumentNotConfirmedException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", "DOCUMENT_CONFIRMATION_REQUIRED", "message", ex.getMessage()));
    }

    @ExceptionHandler(ExecutionFencedException.class)
    public ResponseEntity<Map<String, String>> handleFenced(ExecutionFencedException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", "TASK_STATE_CONFLICT", "message", ex.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> handleState(IllegalStateException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", "TASK_STATE_CONFLICT", "message", ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleInvalid(IllegalArgumentException ex) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", "INVALID_REQUEST", "message", ex.getMessage()));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<Map<String, String>> handleDataAccess(DataAccessException ex) {
        Throwable cause = ex.getMostSpecificCause();
        if (cause instanceof ProductDocumentService.TaskNotOwnedException notOwned) {
            return handleNotOwned(notOwned);
        }
        if (cause instanceof ProductDocumentService.DocumentVersionConflictException conflict) {
            return handleVersionConflict(conflict);
        }
        if (cause instanceof ProductDocumentService.DocumentNotConfirmedException notConfirmed) {
            return handleNotConfirmed(notConfirmed);
        }
        if (cause instanceof ExecutionFencedException fenced) {
            return handleFenced(fenced);
        }
        if (cause instanceof IllegalStateException state) {
            return handleState(state);
        }
        if (cause instanceof IllegalArgumentException invalid) {
            return handleInvalid(invalid);
        }
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "TASK_PERSISTENCE_FAILED", "message", String.valueOf(cause.getMessage())));
    }

    @ExceptionHandler(ModelUnavailableException.class)
    public ResponseEntity<Map<String, String>> handleModelUnavailable(ModelUnavailableException ex) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", ex.errorCode()));
    }

    private static final class EventBuffer implements ResponseSink {
        private final List<Map<String, Object>> events = new ArrayList<>();

        @Override
        public boolean emit(String eventName, Object payload) {
            events.add(Map.of("event", eventName, "data", payload));
            return true;
        }

        List<Map<String, Object>> events() {
            return events;
        }
    }
}
