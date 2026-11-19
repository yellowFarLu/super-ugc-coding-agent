package com.dimension.codeassistant.gateway;

import java.util.Map;
import java.util.UUID;

import com.dimension.codeassistant.apply.ApplyPatchTool;
import com.dimension.codeassistant.apply.ConfirmationRequiredException;
import com.dimension.codeassistant.apply.ConflictException;
import com.dimension.codeassistant.apply.PermissionDeniedException;
import com.dimension.codeassistant.apply.model.ApplyPatchRequest;
import com.dimension.codeassistant.apply.model.ApplyPatchResult;
import com.dimension.codeassistant.observability.Digests;
import com.dimension.codeassistant.observability.EventPublisher;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.observability.TraceEvent;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 应用补丁的唯一入口：权限门、确认与冲突都通过明确的状态码返回，不做静默降级。
 */
@RestController
@RequestMapping("/assistant")
public class ApplyController {

    private final ApplyPatchTool applyPatchTool;
    private final EventPublisher eventPublisher;

    public ApplyController(ApplyPatchTool applyPatchTool, EventPublisher eventPublisher) {
        this.applyPatchTool = applyPatchTool;
        this.eventPublisher = eventPublisher;
    }

    @PostMapping("/apply")
    public ResponseEntity<?> apply(@RequestBody ApplyPatchRequest request) {
        if (request == null || request.patch() == null || request.patch().targetFile() == null
                || isBlank(request.userId()) || isBlank(request.sessionId()) || isBlank(request.turnId())) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
        }
        long startedAt = System.nanoTime();
        try {
            ApplyPatchResult result = applyPatchTool.apply(request);
            publishAdopt(request, result, elapsedMs(startedAt));
            return ResponseEntity.ok(result);
        } catch (PermissionDeniedException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "PERMISSION_DENIED", "reason", ex.getMessage()));
        } catch (ConfirmationRequiredException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "CONFIRMATION_REQUIRED", "reason", ex.getMessage()));
        } catch (ConflictException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "CONFLICT", "conflicts", ex.report().messages()));
        }
    }

    private void publishAdopt(ApplyPatchRequest request, ApplyPatchResult result, long durationMs) {
        String traceId = TraceContext.traceId();
        if (traceId == null) {
            return;
        }
        eventPublisher.publish(new TraceEvent(
                UUID.randomUUID().toString().replace("-", ""),
                traceId,
                request.sessionId(),
                request.turnId(),
                "ADOPT",
                "apply_patch",
                Digests.sha256Prefix(request.patch().newCode()),
                Digests.sha256Prefix(result.snapshotId()),
                durationMs,
                "OK",
                null));
    }

    private long elapsedMs(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
