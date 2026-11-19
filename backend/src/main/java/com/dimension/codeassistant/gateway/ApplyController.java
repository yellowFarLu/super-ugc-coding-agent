package com.dimension.codeassistant.gateway;

import java.util.Map;

import com.dimension.codeassistant.apply.ApplyPatchTool;
import com.dimension.codeassistant.apply.ConfirmationRequiredException;
import com.dimension.codeassistant.apply.ConflictException;
import com.dimension.codeassistant.apply.PermissionDeniedException;
import com.dimension.codeassistant.apply.model.ApplyPatchRequest;
import com.dimension.codeassistant.apply.model.ApplyPatchResult;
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

    public ApplyController(ApplyPatchTool applyPatchTool) {
        this.applyPatchTool = applyPatchTool;
    }

    @PostMapping("/apply")
    public ResponseEntity<?> apply(@RequestBody ApplyPatchRequest request) {
        if (request == null || request.patch() == null || request.patch().targetFile() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
        }
        try {
            ApplyPatchResult result = applyPatchTool.apply(request);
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
}
