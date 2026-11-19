package com.dimension.codeassistant.gateway;

import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.apply.ConfirmationRequiredException;
import com.dimension.codeassistant.apply.ConflictException;
import com.dimension.codeassistant.apply.PermissionDeniedException;
import com.dimension.codeassistant.template.AssembleRequest;
import com.dimension.codeassistant.template.AssembleResult;
import com.dimension.codeassistant.template.TemplateAssembler;
import com.dimension.codeassistant.template.TemplateDefinition;
import com.dimension.codeassistant.template.TemplateParamException;
import com.dimension.codeassistant.template.TemplateRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 模板目录与参数化装配入口。装配失败按原因返回明确状态码，不做静默半成品。
 */
@RestController
@RequestMapping("/assistant/templates")
public class TemplateController {

    private final TemplateRegistry registry;
    private final TemplateAssembler assembler;

    public TemplateController(TemplateRegistry registry, TemplateAssembler assembler) {
        this.registry = registry;
        this.assembler = assembler;
    }

    @GetMapping
    public List<TemplateDefinition> list() {
        return registry.list();
    }

    @PostMapping("/assemble")
    public ResponseEntity<?> assemble(@RequestBody AssembleRequest request) {
        if (request == null || isBlank(request.templateId()) || isBlank(request.userId())
                || isBlank(request.sessionId()) || isBlank(request.turnId())) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
        }
        try {
            return ResponseEntity.ok(assembler.assemble(request));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "TEMPLATE_NOT_FOUND", "reason", ex.getMessage()));
        } catch (TemplateParamException ex) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "TEMPLATE_PARAMS_REJECTED",
                    "missing", ex.missing(),
                    "invalid", ex.invalid()));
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

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
