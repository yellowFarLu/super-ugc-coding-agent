package com.dimension.codeassistant.gateway;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.apply.ConfirmationRequiredException;
import com.dimension.codeassistant.apply.ConflictException;
import com.dimension.codeassistant.apply.PermissionDeniedException;
import com.dimension.codeassistant.template.AssembleRequest;
import com.dimension.codeassistant.template.AssembleResult;
import com.dimension.codeassistant.template.PersonalTemplate;
import com.dimension.codeassistant.template.PersonalTemplateService;
import com.dimension.codeassistant.template.TemplateAssembler;
import com.dimension.codeassistant.template.TemplateDefinition;
import com.dimension.codeassistant.template.TemplateParamException;
import com.dimension.codeassistant.template.TemplateParamSchema;
import com.dimension.codeassistant.template.TemplateRegistry;
import com.dimension.codeassistant.template.VariableDeclaration;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 模板目录与参数化装配入口。装配失败按原因返回明确状态码，不做静默半成品。
 */
@RestController
@RequestMapping("/assistant/templates")
public class TemplateController {

    private final TemplateRegistry registry;
    private final TemplateAssembler assembler;
    private final PersonalTemplateService personalTemplateService;

    public TemplateController(TemplateRegistry registry, TemplateAssembler assembler,
                              PersonalTemplateService personalTemplateService) {
        this.registry = registry;
        this.assembler = assembler;
        this.personalTemplateService = personalTemplateService;
    }

    /**
     * 内置模板 + 当前用户可见的个人模板；带 owner/visibility/version 供页面区分。
     */
    @GetMapping
    public List<TemplateView> list(@RequestParam(required = false) String userId) {
        List<TemplateView> views = new ArrayList<>();
        for (TemplateDefinition definition : registry.list()) {
            views.add(new TemplateView(definition.id(), definition.name(), definition.description(),
                    definition.targetFile(), definition.params(), definition.declaredVariables(),
                    "BUILTIN", "PUBLIC", 1));
        }
        if (userId != null && !userId.isBlank()) {
            for (PersonalTemplate template : personalTemplateService.listVisible(userId)) {
                views.add(new TemplateView(template.id(), template.name(), template.description(),
                        template.targetFile(), template.params(), template.declaredVariables(),
                        template.ownerUserId(), template.visibility(), template.version()));
            }
        }
        return views;
    }

    @PostMapping("/personal")
    public ResponseEntity<?> createPersonal(@RequestBody CreatePersonalTemplateRequest request) {
        if (request == null || isBlank(request.userId())) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
        }
        try {
            return ResponseEntity.ok(personalTemplateService.create(request.userId(),
                    new PersonalTemplateService.CreateCommand(
                            request.baseTemplateId(), request.name(), request.description(),
                            request.targetFile(), request.body(), request.params(),
                            request.declaredVariables(), request.visibility())));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "PERSONAL_TEMPLATE_REJECTED", "reason", ex.getMessage()));
        }
    }

    @PatchMapping("/personal/{id}")
    public ResponseEntity<?> updatePersonal(@PathVariable String id,
                                            @RequestBody UpdatePersonalTemplateRequest request) {
        if (request == null || isBlank(request.userId())) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
        }
        try {
            return ResponseEntity.ok(personalTemplateService.update(id, request.userId(),
                    new PersonalTemplateService.UpdateCommand(
                            request.name(), request.description(), request.body(), request.visibility())));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "PERSONAL_TEMPLATE_NOT_FOUND", "reason", ex.getMessage()));
        }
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

    public record TemplateView(
            String id,
            String name,
            String description,
            String targetFile,
            List<TemplateParamSchema> params,
            List<VariableDeclaration> declaredVariables,
            String owner,
            String visibility,
            int version) {
    }

    public record CreatePersonalTemplateRequest(
            String userId,
            String baseTemplateId,
            String name,
            String description,
            String targetFile,
            String body,
            List<TemplateParamSchema> params,
            List<VariableDeclaration> declaredVariables,
            String visibility) {
    }

    public record UpdatePersonalTemplateRequest(
            String userId,
            String name,
            String description,
            String body,
            String visibility) {
    }
}
