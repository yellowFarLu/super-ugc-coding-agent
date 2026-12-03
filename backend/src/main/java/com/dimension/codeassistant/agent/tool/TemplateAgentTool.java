package com.dimension.codeassistant.agent.tool;

import com.dimension.codeassistant.apply.ConfirmationRequiredException;
import com.dimension.codeassistant.apply.ConflictException;
import com.dimension.codeassistant.apply.PermissionDeniedException;
import com.dimension.codeassistant.template.AssembleRequest;
import com.dimension.codeassistant.template.AssembleResult;
import com.dimension.codeassistant.template.TemplateAssembler;
import com.dimension.codeassistant.template.TemplateParamException;
import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 模板装配工具：只包装 {@link TemplateAssembler}，参数校验、渲染、冲突检测、
 * 快照与 ApplyRecord 全部复用现有写链路。
 */
@Component
public class TemplateAgentTool implements AgentTool {

    public static final String NAME = "template_assemble";

    private static final String DESCRIPTION =
            "按模板 ID 与参数渲染玩法代码并写入编辑器；复用现有参数校验、冲突检测、快照与权限门。写入操作。";
    private static final String SCHEMA = """
            {"type":"object","additionalProperties":false,
             "properties":{
               "templateId":{"type":"string","minLength":1},
               "params":{"type":"object","additionalProperties":{"type":"string"}},
               "confirmed":{"type":"boolean"}
             },
             "required":["templateId"]}
            """;

    private final TemplateAssembler assembler;
    private final ObjectMapper objectMapper;
    private final JsonNode inputSchema;

    public TemplateAgentTool(TemplateAssembler assembler, ToolRegistry toolRegistry, ObjectMapper objectMapper) {
        this.assembler = assembler;
        this.objectMapper = objectMapper;
        this.inputSchema = PsdAgentTool.parse(objectMapper, SCHEMA);
        toolRegistry.register(ToolDefinition.of(NAME, ToolPermission.WRITE));
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return DESCRIPTION;
    }

    @Override
    public ToolPermission permission() {
        return ToolPermission.WRITE;
    }

    @Override
    public JsonNode inputSchema() {
        return inputSchema;
    }

    @Override
    public Duration timeout() {
        return Duration.ofSeconds(60);
    }

    @Override
    public ToolResult execute(ToolCommand command, ToolExecutionContext context) {
        JsonNode arguments = command.arguments();
        try {
            AssembleResult result = assembler.assemble(new AssembleRequest(
                    context.userId(),
                    context.sessionId(),
                    command.stepId(),
                    PsdAgentTool.text(arguments, "templateId"),
                    params(arguments.path("params")),
                    confirmed(arguments)));
            return new ToolResult(ToolResult.Status.OK,
                    "模板 " + result.templateId() + " 已装配，applied=" + result.applied()
                            + "，snapshot=" + result.snapshotId(),
                    objectMapper.valueToTree(result), null);
        } catch (TemplateParamException ex) {
            ObjectNode data = objectMapper.createObjectNode();
            ex.missing().forEach(data.putArray("missing")::add);
            ex.invalid().forEach(data.putArray("invalid")::add);
            return new ToolResult(ToolResult.Status.FAILED, ex.getMessage(), data, "TEMPLATE_PARAMS_REJECTED");
        } catch (PermissionDeniedException ex) {
            return new ToolResult(ToolResult.Status.FAILED, ex.getMessage(), null, "PERMISSION_DENIED");
        } catch (ConfirmationRequiredException ex) {
            return new ToolResult(ToolResult.Status.FAILED, ex.getMessage(), null, ToolGateway.CONFIRMATION_REQUIRED);
        } catch (ConflictException ex) {
            ObjectNode data = objectMapper.createObjectNode();
            ex.report().messages().forEach(data.putArray("conflicts")::add);
            return new ToolResult(ToolResult.Status.FAILED, String.join("；", ex.report().messages()), data,
                    "CONFLICT");
        } catch (IllegalArgumentException ex) {
            return new ToolResult(ToolResult.Status.FAILED, ex.getMessage(), null, "TEMPLATE_NOT_FOUND");
        } catch (RuntimeException ex) {
            return new ToolResult(ToolResult.Status.FAILED, PsdAgentTool.message(ex), null, "TEMPLATE_ASSEMBLE_FAILED");
        }
    }

    /** 直接用户提交沿用旧 confirmed；Agent 调用省略时由文档门与权限门代表用户确认。 */
    private static boolean confirmed(JsonNode arguments) {
        JsonNode value = arguments.path("confirmed");
        return value.isMissingNode() || value.isNull() || value.asBoolean(true);
    }

    private static Map<String, String> params(JsonNode node) {
        Map<String, String> params = new LinkedHashMap<>();
        if (node != null && node.isObject()) {
            node.fields().forEachRemaining(entry -> params.put(entry.getKey(), entry.getValue().asText()));
        }
        return params;
    }
}
