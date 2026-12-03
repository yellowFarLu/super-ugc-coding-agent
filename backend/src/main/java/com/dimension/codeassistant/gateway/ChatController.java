package com.dimension.codeassistant.gateway;

import java.util.Map;

import com.dimension.codeassistant.compliance.InputSafetyGateway;
import com.dimension.codeassistant.compliance.SafetyDecision;
import com.dimension.codeassistant.orchestration.AssistantChatService;
import com.dimension.codeassistant.orchestration.ChatRequest;
import com.dimension.codeassistant.orchestration.ChatRequestException;
import com.dimension.codeassistant.orchestration.ChatResponse;
import com.dimension.codeassistant.orchestration.ModelUnavailableException;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionRepository;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
public class ChatController {

    private final AssistantChatService chatService;
    private final InputSafetyGateway inputSafetyGateway;
    private final SessionRepository sessionRepository;
    private final SseStreams sseStreams;

    public ChatController(AssistantChatService chatService, InputSafetyGateway inputSafetyGateway,
                          SessionRepository sessionRepository, SseStreams sseStreams) {
        this.chatService = chatService;
        this.inputSafetyGateway = inputSafetyGateway;
        this.sessionRepository = sessionRepository;
        this.sseStreams = sseStreams;
    }

    @PostMapping("/api/chat")
    public ResponseEntity<?> chat(@Valid @RequestBody ChatRequest request) {
        SafetyDecision decision = checkInput(request);
        if (decision.blocked()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "SAFETY_BLOCKED",
                    "rules", decision.rules(),
                    "message", "输入触发安全拦截：" + String.join(",", decision.rules())));
        }
        return ResponseEntity.ok(chatService.handle(new ChatRequest(request.sessionId(), decision.text(), request.scope(), request.image())));
    }

    /** 流式对话入口：meta → delta* → done / error，事件体均为 JSON。 */
    @PostMapping(value = "/api/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(@Valid @RequestBody ChatRequest request) {
        SafetyDecision decision = checkInput(request);
        if (decision.blocked()) {
            return sseStreams.start(sender -> sender.send("error", Map.of(
                    "code", "SAFETY_BLOCKED",
                    "message", "输入触发安全拦截：" + String.join(",", decision.rules()))));
        }
        ChatRequest safeRequest = new ChatRequest(request.sessionId(), decision.text(), request.scope(), request.image());
        return sseStreams.start(sender -> chatService.stream(safeRequest, sender));
    }

    private SafetyDecision checkInput(ChatRequest request) {
        String userId = sessionRepository.find(request.sessionId()).map(SessionRecord::userId).orElse(null);
        return inputSafetyGateway.checkInput(request.sessionId(), userId, request.message());
    }

    @ExceptionHandler(ModelUnavailableException.class)
    public ResponseEntity<Map<String, String>> handleModelUnavailable(ModelUnavailableException ex) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", ex.errorCode()));
    }

    @ExceptionHandler(ChatRequestException.class)
    public ResponseEntity<Map<String, String>> handleChatRequest(ChatRequestException ex) {
        HttpStatus status = "INVALID_REQUEST".equals(ex.errorCode())
                ? HttpStatus.BAD_REQUEST : HttpStatus.CONFLICT;
        return ResponseEntity.status(status)
                .body(Map.of("error", ex.errorCode(), "message", ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST", "message", ex.getMessage()));
    }
}
