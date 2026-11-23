package com.dimension.codeassistant.gateway;

import java.util.Map;

import com.dimension.codeassistant.compliance.InputSafetyGateway;
import com.dimension.codeassistant.compliance.SafetyDecision;
import com.dimension.codeassistant.orchestration.AssistantChatService;
import com.dimension.codeassistant.orchestration.ChatRequest;
import com.dimension.codeassistant.orchestration.ChatResponse;
import com.dimension.codeassistant.orchestration.ModelUnavailableException;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ChatController {

    private final AssistantChatService chatService;
    private final InputSafetyGateway inputSafetyGateway;

    public ChatController(AssistantChatService chatService, InputSafetyGateway inputSafetyGateway) {
        this.chatService = chatService;
        this.inputSafetyGateway = inputSafetyGateway;
    }

    @PostMapping("/api/chat")
    public ResponseEntity<?> chat(@Valid @RequestBody ChatRequest request) {
        SafetyDecision decision = inputSafetyGateway.checkInput(request.message());
        if (decision.blocked()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "SAFETY_BLOCKED",
                    "rules", decision.rules(),
                    "message", "输入触发安全拦截：" + String.join(",", decision.rules())));
        }
        return ResponseEntity.ok(chatService.handle(new ChatRequest(request.sessionId(), decision.text())));
    }

    @ExceptionHandler(ModelUnavailableException.class)
    public ResponseEntity<Map<String, String>> handleModelUnavailable(ModelUnavailableException ex) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", ex.errorCode()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST", "message", ex.getMessage()));
    }
}
