package com.dimension.codeassistant.gateway;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.agent.runtime.DirectUserActionAdapter;
import com.dimension.codeassistant.agent.runtime.StartTask;
import com.dimension.codeassistant.agent.tool.TemplateAgentTool;
import com.dimension.codeassistant.agent.tool.ToolCommand;
import com.dimension.codeassistant.agent.tool.ToolGateway;
import com.dimension.codeassistant.agent.tool.ToolResult;
import com.dimension.codeassistant.template.AssembleRequest;
import com.dimension.codeassistant.template.AssembleResult;
import com.dimension.codeassistant.template.PersonalTemplate;
import com.dimension.codeassistant.template.PersonalTemplateService;
import com.dimension.codeassistant.template.TemplateDefinition;
import com.dimension.codeassistant.template.TemplateParamSchema;
import com.dimension.codeassistant.template.TemplateRegistry;
import com.dimension.codeassistant.template.VariableDeclaration;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
    private final PersonalTemplateService personalTemplateService;
    private final DirectUserActionAdapter adapter;
    private final ObjectMapper objectMapper;

    public TemplateController(TemplateRegistry registry, PersonalTemplateService personalTemplateService,
                              DirectUserActionAdapter adapter, ObjectMapper objectMapper) {
        this.registry = registry;
        this.personalTemplateService = personalTemplateService;
        this.adapter = adapter;
        this.objectMapper = objectMapper;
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
    public ResponseEntity<?> assemble(@RequestBody AssembleRequest request) throws JsonProcessingException {
        if (request == null || isBlank(request.templateId()) || isBlank(request.userId())
                || isBlank(request.sessionId()) || isBlank(request.turnId())) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
        }
        ObjectNode arguments = objectMapper.createObjectNode();
        arguments.put("templateId", request.templateId());
        arguments.set("params", objectMapper.valueToTree(request.params() == null ? Map.of() : request.params()));
        arguments.put("confirmed", request.confirmed());
        DirectUserActionAdapter.DirectActionResult action;
        try {
            action = adapter.executeWithResult(
                    new StartTask(request.sessionId(), TemplateAgentTool.NAME, "直接提交 template_assemble",
                            null, null, null, null, request.userId()),
                    new ToolCommand(null, request.turnId(), arguments),
                    (event, payload) -> true);
        } catch (DirectUserActionAdapter.DirectActionInProgressException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", DirectUserActionAdapter.DirectActionInProgressException.CODE,
                            "message", text(ex.getMessage())));
        }
        ToolResult tool = action.toolResult();
        if (tool.status() == ToolResult.Status.OK) {
            return ResponseEntity.ok(objectMapper.treeToValue(tool.structuredData(), AssembleResult.class));
        }
        return switch (tool.errorCode() == null ? "" : tool.errorCode()) {
            case "TEMPLATE_NOT_FOUND" -> ResponseEntity.badRequest()
                    .body(Map.of("error", "TEMPLATE_NOT_FOUND", "reason", text(tool.content())));
            case "TEMPLATE_PARAMS_REJECTED" -> ResponseEntity.badRequest().body(Map.of(
                    "error", "TEMPLATE_PARAMS_REJECTED",
                    "missing", values(tool, "missing"),
                    "invalid", values(tool, "invalid")));
            case ToolGateway.PERMISSION_DENIED -> ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "PERMISSION_DENIED", "reason", text(tool.content())));
            case ToolGateway.CONFIRMATION_REQUIRED -> ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "CONFIRMATION_REQUIRED", "reason", text(tool.content())));
            case "CONFLICT" -> ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "CONFLICT", "conflicts", values(tool, "conflicts")));
            default -> ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", tool.errorCode() == null ? "TEMPLATE_ASSEMBLE_FAILED" : tool.errorCode(),
                            "reason", text(tool.content())));
        };
    }

    private List<String> values(ToolResult tool, String field) {
        if (tool.structuredData() == null || !tool.structuredData().has(field)) {
            return List.of();
        }
        return objectMapper.convertValue(tool.structuredData().path(field),
                objectMapper.getTypeFactory().constructCollectionType(List.class, String.class));
    }

    private static String text(String value) {
        return value == null ? "" : value;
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
