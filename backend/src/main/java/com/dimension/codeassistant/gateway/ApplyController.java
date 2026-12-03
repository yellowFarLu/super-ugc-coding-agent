package com.dimension.codeassistant.gateway;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.dimension.codeassistant.agent.runtime.DirectUserActionAdapter;
import com.dimension.codeassistant.agent.runtime.StartTask;
import com.dimension.codeassistant.agent.tool.ApplyPatchAgentTool;
import com.dimension.codeassistant.agent.tool.ToolCommand;
import com.dimension.codeassistant.agent.tool.ToolGateway;
import com.dimension.codeassistant.agent.tool.ToolResult;
import com.dimension.codeassistant.apply.model.ApplyPatchRequest;
import com.dimension.codeassistant.apply.model.ApplyPatchResult;
import com.dimension.codeassistant.apply.model.CodePatch;
import com.dimension.codeassistant.observability.Digests;
import com.dimension.codeassistant.observability.EventPublisher;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.observability.TraceEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 应用补丁的唯一入口：权限门、确认与冲突都通过明确的状态码返回，不做静默降级。
 * 直接页面提交统一经 {@link DirectUserActionAdapter} 进入同一任务/工具执行，
 * 旧 {@code confirmed}、冲突检测与审计语义保持不变。
 */
@RestController
@RequestMapping("/assistant")
public class ApplyController {

    private final DirectUserActionAdapter adapter;
    private final EventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    public ApplyController(DirectUserActionAdapter adapter, EventPublisher eventPublisher, ObjectMapper objectMapper) {
        this.adapter = adapter;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/apply")
    public ResponseEntity<?> apply(@RequestBody ApplyPatchRequest request) {
        if (request == null || request.patch() == null || request.patch().targetFile() == null
                || isBlank(request.userId()) || isBlank(request.sessionId()) || isBlank(request.turnId())) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
        }
        long startedAt = System.nanoTime();
        DirectUserActionAdapter.DirectActionResult action;
        try {
            action = adapter.executeWithResult(
                    new StartTask(request.sessionId(), ApplyPatchAgentTool.NAME, "直接提交 apply_patch",
                            null, null, null, null, request.userId()),
                    new ToolCommand(null, request.turnId(), arguments(request)),
                    (event, payload) -> true);
        } catch (DirectUserActionAdapter.DirectActionInProgressException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", DirectUserActionAdapter.DirectActionInProgressException.CODE,
                            "message", text(ex.getMessage())));
        }
        ToolResult tool = action.toolResult();
        if (tool.status() == ToolResult.Status.OK) {
            ApplyPatchResult result;
            try {
                result = objectMapper.treeToValue(tool.structuredData(), ApplyPatchResult.class);
            } catch (JsonProcessingException ex) {
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body(Map.of("error", "APPLY_RESULT_UNREADABLE", "reason", ex.getMessage()));
            }
            if (!action.replayed()) {
                publishAdopt(request, result, elapsedMs(startedAt));
            }
            return ResponseEntity.ok(result);
        }
        return switch (tool.errorCode() == null ? "" : tool.errorCode()) {
            case ToolGateway.PERMISSION_DENIED -> ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "PERMISSION_DENIED", "reason", text(tool.content())));
            case ToolGateway.CONFIRMATION_REQUIRED -> ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "CONFIRMATION_REQUIRED", "reason", text(tool.content())));
            case "CONFLICT" -> ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "CONFLICT", "conflicts", conflicts(tool)));
            case ToolGateway.INVALID_ARGUMENTS -> ResponseEntity.badRequest()
                    .body(Map.of("error", "INVALID_ARGUMENTS", "reason", text(tool.content())));
            default -> ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", tool.errorCode() == null ? "APPLY_PATCH_FAILED" : tool.errorCode(),
                            "reason", text(tool.content())));
        };
    }

    private ObjectNode arguments(ApplyPatchRequest request) {
        CodePatch patch = request.patch();
        ObjectNode arguments = objectMapper.createObjectNode();
        arguments.put("targetFile", patch.targetFile());
        arguments.set("start", objectMapper.valueToTree(patch.start()));
        arguments.set("end", objectMapper.valueToTree(patch.end()));
        if (patch.oldCode() != null) {
            arguments.put("oldCode", patch.oldCode());
        }
        if (patch.newCode() != null) {
            arguments.put("newCode", patch.newCode());
        }
        if (patch.declaredVariables() != null) {
            arguments.set("declaredVariables", objectMapper.valueToTree(patch.declaredVariables()));
        }
        if (patch.referencedSymbols() != null) {
            arguments.set("referencedSymbols", objectMapper.valueToTree(patch.referencedSymbols()));
        }
        arguments.put("confirmed", request.confirmed());
        return arguments;
    }

    private List<String> conflicts(ToolResult tool) {
        if (tool.structuredData() == null) {
            return List.of(text(tool.content()));
        }
        return objectMapper.convertValue(tool.structuredData().path("conflicts"),
                objectMapper.getTypeFactory().constructCollectionType(List.class, String.class));
    }

    private static String text(String value) {
        return value == null ? "" : value;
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
