package com.dimension.codeassistant.agent.tool;

import com.dimension.codeassistant.apply.ApplyPatchTool;
import com.dimension.codeassistant.apply.ConfirmationRequiredException;
import com.dimension.codeassistant.apply.ConflictException;
import com.dimension.codeassistant.apply.PermissionDeniedException;
import com.dimension.codeassistant.apply.model.ApplyPatchRequest;
import com.dimension.codeassistant.apply.model.ApplyPatchResult;
import com.dimension.codeassistant.apply.model.CodePatch;
import com.dimension.codeassistant.context.EditorBridgeException;
import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.VariableSpec;
import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 编辑器写入工具：只包装 {@link ApplyPatchTool}，权限门、冲突检测、写入、变量注册、
 * 快照、ApplyRecord 与失败补偿全部复用现有实现。
 */
@Component
public class ApplyPatchAgentTool implements AgentTool {

    public static final String NAME = ApplyPatchTool.TOOL_NAME;

    private static final String DESCRIPTION =
            "把一段代码补丁写入编辑器：复用现有权限门、冲突检测、变量注册、快照与回滚。写入操作。";
    private static final String SCHEMA = """
            {"type":"object","additionalProperties":false,
             "properties":{
               "targetFile":{"type":"string","minLength":1},
               "start":{"type":"object","additionalProperties":false,
                        "properties":{"line":{"type":"integer","minimum":0},"character":{"type":"integer","minimum":0}},
                        "required":["line","character"]},
               "end":{"type":"object","additionalProperties":false,
                      "properties":{"line":{"type":"integer","minimum":0},"character":{"type":"integer","minimum":0}},
                      "required":["line","character"]},
               "oldCode":{"type":"string"},
               "newCode":{"type":"string","minLength":1},
               "declaredVariables":{"type":"array","items":{
                   "type":"object","additionalProperties":false,
                   "properties":{"name":{"type":"string","minLength":1},"type":{"type":"string"},"initialValue":{"type":"string"}},
                   "required":["name"]}},
               "referencedSymbols":{"type":"array","items":{"type":"string"}},
               "confirmed":{"type":"boolean"}
             },
             "required":["targetFile","start","end","newCode"]}
            """;

    private final ApplyPatchTool applyPatchTool;
    private final ObjectMapper objectMapper;
    private final JsonNode inputSchema;

    public ApplyPatchAgentTool(ApplyPatchTool applyPatchTool, ToolRegistry toolRegistry, ObjectMapper objectMapper) {
        this.applyPatchTool = applyPatchTool;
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
            CodePatch patch = new CodePatch(
                    PsdAgentTool.text(arguments, "targetFile"),
                    position(arguments.path("start")),
                    position(arguments.path("end")),
                    PsdAgentTool.text(arguments, "oldCode"),
                    PsdAgentTool.text(arguments, "newCode"),
                    variables(arguments.path("declaredVariables")),
                    texts(arguments.path("referencedSymbols")));
            ApplyPatchResult result = applyPatchTool.apply(new ApplyPatchRequest(
                    context.userId(), context.sessionId(), command.stepId(), patch, confirmed(arguments)));
            return new ToolResult(ToolResult.Status.OK,
                    "补丁已写入，applied=" + result.applied() + "，snapshot=" + result.snapshotId(),
                    objectMapper.valueToTree(result), null);
        } catch (PermissionDeniedException ex) {
            return new ToolResult(ToolResult.Status.FAILED, ex.getMessage(), null, ToolGateway.PERMISSION_DENIED);
        } catch (ConfirmationRequiredException ex) {
            return new ToolResult(ToolResult.Status.FAILED, ex.getMessage(), null, ToolGateway.CONFIRMATION_REQUIRED);
        } catch (ConflictException ex) {
            ObjectNode data = objectMapper.createObjectNode();
            ex.report().messages().forEach(data.putArray("conflicts")::add);
            return new ToolResult(ToolResult.Status.FAILED, String.join("；", ex.report().messages()), data,
                    "CONFLICT");
        } catch (EditorBridgeException ex) {
            ObjectNode data = objectMapper.createObjectNode()
                    .put("editorErrorCode", ex.code())
                    .put("message", ex.getMessage());
            return new ToolResult(ToolResult.Status.FAILED, ex.getMessage(), data, "EDITOR_WRITE_FAILED");
        } catch (IllegalArgumentException ex) {
            return new ToolResult(ToolResult.Status.FAILED, ex.getMessage(), null, ToolGateway.INVALID_ARGUMENTS);
        } catch (RuntimeException ex) {
            return new ToolResult(ToolResult.Status.FAILED, PsdAgentTool.message(ex), null, "APPLY_PATCH_FAILED");
        }
    }

    private static Position position(JsonNode node) {
        return new Position(node.path("line").asInt(), node.path("character").asInt());
    }

    private static List<VariableSpec> variables(JsonNode node) {
        List<VariableSpec> variables = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode variable : node) {
                variables.add(new VariableSpec(
                        variable.path("name").asText(),
                        variable.path("type").isMissingNode() || variable.path("type").isNull()
                                ? null : variable.path("type").asText(),
                        variable.path("initialValue").isMissingNode() || variable.path("initialValue").isNull()
                                ? null : variable.path("initialValue").asText()));
            }
        }
        return variables;
    }

    private static List<String> texts(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node != null && node.isArray()) {
            node.forEach(value -> values.add(value.asText()));
        }
        return values;
    }

    /** 直接用户提交沿用旧 confirmed；Agent 调用省略时由文档门与权限门代表用户确认。 */
    private static boolean confirmed(JsonNode arguments) {
        JsonNode value = arguments.path("confirmed");
        return value.isMissingNode() || value.isNull() || value.asBoolean(true);
    }
}
