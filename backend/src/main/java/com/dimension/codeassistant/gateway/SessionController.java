package com.dimension.codeassistant.gateway;

import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.session.SessionMessage;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 会话管理入口。删除为软删；fork 由调用方显式选择是否继承上下文。
 */
@RestController
@RequestMapping("/assistant/sessions")
public class SessionController {

    private final SessionService sessionService;

    public SessionController(SessionService sessionService) {
        this.sessionService = sessionService;
    }

    @GetMapping
    public List<SessionRecord> list(@RequestParam String userId) {
        return sessionService.list(userId);
    }

    @PostMapping
    public ResponseEntity<?> create(@RequestBody CreateSessionRequest request) {
        if (request == null || isBlank(request.userId())) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
        }
        return ResponseEntity.ok(sessionService.create(request.userId(), request.title()));
    }

    @PatchMapping("/{sessionId}")
    public ResponseEntity<?> rename(@PathVariable String sessionId, @RequestBody RenameSessionRequest request) {
        if (request == null || isBlank(request.userId())) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
        }
        try {
            return ResponseEntity.ok(sessionService.rename(sessionId, request.userId(), request.title()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "SESSION_NOT_FOUND", "reason", ex.getMessage()));
        }
    }

    @DeleteMapping("/{sessionId}")
    public ResponseEntity<?> delete(@PathVariable String sessionId, @RequestParam String userId) {
        try {
            sessionService.delete(sessionId, userId);
            return ResponseEntity.ok(Map.of("deleted", true));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "SESSION_NOT_FOUND", "reason", ex.getMessage()));
        }
    }

    @GetMapping("/search")
    public List<SessionMessage> search(@RequestParam String userId, @RequestParam String keyword) {
        return sessionService.search(userId, keyword);
    }

    /**
     * 读取会话消息，按归属校验；不存在或不属于该用户统一 404。
     */
    @GetMapping("/{sessionId}/messages")
    public ResponseEntity<?> messages(@PathVariable String sessionId, @RequestParam String userId) {
        try {
            return ResponseEntity.ok(sessionService.messages(sessionId, userId));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "SESSION_NOT_FOUND", "reason", ex.getMessage()));
        }
    }

    @PostMapping("/{sessionId}/fork")
    public ResponseEntity<?> fork(@PathVariable String sessionId, @RequestBody ForkSessionRequest request) {
        if (request == null || isBlank(request.userId())) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
        }
        try {
            return ResponseEntity.ok(sessionService.fork(sessionId, request.userId(), request.inheritContext()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "SESSION_NOT_FOUND", "reason", ex.getMessage()));
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    public record CreateSessionRequest(String userId, String title) {
    }

    public record RenameSessionRequest(String userId, String title) {
    }

    public record ForkSessionRequest(String userId, boolean inheritContext) {
    }
}
