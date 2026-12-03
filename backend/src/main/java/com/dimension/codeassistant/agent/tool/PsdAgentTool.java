package com.dimension.codeassistant.agent.tool;

import com.dimension.codeassistant.psd.PsdGenerateResult;
import com.dimension.codeassistant.psd.PsdParseException;
import com.dimension.codeassistant.psd.PsdUiService;
import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * PSD 转 UI 写入工具：只包装 {@link PsdUiService}，不重写 PSD 解码、切图导出与编辑器回写。
 * 生成 UI 属于副作用操作，Agent 调用必须经产品文档确认门与工具权限门。
 */
@Component
public class PsdAgentTool implements AgentTool {

    public static final String NAME = "psd_generate_ui";

    private static final String DESCRIPTION =
            "解析本地 .psd 文件并生成 ac.* UI 代码，导出切图并回写编辑器；属于写入操作。";
    private static final String SCHEMA = """
            {"type":"object","additionalProperties":false,
             "properties":{
               "path":{"type":"string","minLength":1},
               "indices":{"type":"array","items":{"type":"integer"}},
               "assetDirectory":{"type":"string"},
               "typeOverrides":{"type":"object","additionalProperties":{"type":"string"}}
             },
             "required":["path"]}
            """;

    private final PsdUiService psdUiService;
    private final ObjectMapper objectMapper;
    private final JsonNode inputSchema;

    public PsdAgentTool(PsdUiService psdUiService, ToolRegistry toolRegistry, ObjectMapper objectMapper) {
        this.psdUiService = psdUiService;
        this.objectMapper = objectMapper;
        this.inputSchema = parse(objectMapper, SCHEMA);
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
            PsdGenerateResult result = psdUiService.generate(
                    Path.of(text(arguments, "path")),
                    indices(arguments.path("indices")),
                    text(arguments, "assetDirectory"),
                    typeOverrides(arguments.path("typeOverrides")));
            JsonNode data = objectMapper.valueToTree(result);
            String content = "PSD 转 UI 完成：生成 " + result.slices().size() + " 张切图，UI=" + result.uiName()
                    + "，回写编辑器=" + result.inserted() + (result.insertError() == null ? "" :
                    "（" + result.insertError() + "）")
                    + "，注册工程 UI=" + result.registered() + (result.registrationError() == null ? "" :
                    "（" + result.registrationError() + "）");
            return new ToolResult(ToolResult.Status.OK, content, data, null);
        } catch (PsdParseException ex) {
            return new ToolResult(ToolResult.Status.FAILED, ex.getMessage(), null, "PSD_PARSE_FAILED");
        } catch (IllegalArgumentException ex) {
            return new ToolResult(ToolResult.Status.FAILED, ex.getMessage(), null, "INVALID_ARGUMENTS");
        } catch (RuntimeException ex) {
            return new ToolResult(ToolResult.Status.FAILED, message(ex), null, "PSD_GENERATE_FAILED");
        }
    }

    static JsonNode parse(ObjectMapper objectMapper, String schema) {
        try {
            return objectMapper.readTree(schema);
        } catch (Exception ex) {
            throw new IllegalStateException("Cannot parse agent tool input schema", ex);
        }
    }

    static String text(JsonNode arguments, String field) {
        JsonNode value = arguments == null ? null : arguments.path(field);
        if (value == null || value.isMissingNode() || value.isNull()) {
            return null;
        }
        String text = value.asText();
        return text == null || text.isBlank() ? null : text;
    }

    static String message(RuntimeException ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }

    private static List<Integer> indices(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        List<Integer> indices = new ArrayList<>();
        for (JsonNode value : node) {
            indices.add(value.asInt());
        }
        return indices;
    }

    private static Map<Integer, String> typeOverrides(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return Map.of();
        }
        Map<Integer, String> overrides = new LinkedHashMap<>();
        node.fields().forEachRemaining(entry -> {
            try {
                overrides.put(Integer.parseInt(entry.getKey()), entry.getValue().asText());
            } catch (NumberFormatException ex) {
                throw new PsdParseException("Invalid layer index: " + entry.getKey(), ex);
            }
        });
        return overrides;
    }
}
