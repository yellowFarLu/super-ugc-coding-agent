package com.dimension.codeassistant.agent.tool;

import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.EditorBridgeException;
import com.dimension.codeassistant.context.model.CursorContext;
import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.Selection;
import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 编辑器只读工具：读取当前文档、光标、选区与工程符号，不修改编辑器。
 * 编辑器写入统一走 {@link ApplyPatchAgentTool}，不在本工具复制编辑器协议。
 */
@Component
public class EditorAgentTool implements AgentTool {

    public static final String NAME = "editor_read";

    private static final String DESCRIPTION = "读取编辑器当前文档、光标、选区与工程符号；只读，不修改编辑器。";
    private static final String SCHEMA = """
            {"type":"object","additionalProperties":false,
             "properties":{"includeSelection":{"type":"boolean"}}}
            """;

    private final EditorBridge editorBridge;
    private final ObjectMapper objectMapper;
    private final JsonNode inputSchema;

    public EditorAgentTool(EditorBridge editorBridge, ToolRegistry toolRegistry, ObjectMapper objectMapper) {
        this.editorBridge = editorBridge;
        this.objectMapper = objectMapper;
        this.inputSchema = PsdAgentTool.parse(objectMapper, SCHEMA);
        toolRegistry.register(ToolDefinition.of(NAME, ToolPermission.READ));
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
        return ToolPermission.READ;
    }

    @Override
    public JsonNode inputSchema() {
        return inputSchema;
    }

    @Override
    public Duration timeout() {
        return Duration.ofSeconds(15);
    }

    @Override
    public ToolResult execute(ToolCommand command, ToolExecutionContext context) {
        try {
            String document = editorBridge.getDocument();
            CursorContext cursor = editorBridge.getCursorContext();
            Selection selection = editorBridge.getSelection();
            List<ProjectSymbol> symbols = editorBridge.listProjectSymbols();

            ObjectNode data = objectMapper.createObjectNode();
            data.put("document", document == null ? "" : document);
            data.put("scope", editorBridge.getScope());
            if (cursor != null) {
                data.set("cursor", objectMapper.createObjectNode()
                        .put("file", cursor.file())
                        .put("line", cursor.position() == null ? 0 : cursor.position().line())
                        .put("character", cursor.position() == null ? 0 : cursor.position().character()));
            }
            if (selection != null && selection.text() != null && !selection.text().isBlank()) {
                data.set("selection", objectMapper.createObjectNode()
                        .put("text", selection.text())
                        .put("startLine", selection.start() == null ? 0 : selection.start().line())
                        .put("endLine", selection.end() == null ? 0 : selection.end().line()));
            }
            ArrayNode symbolNodes = data.putArray("symbols");
            for (ProjectSymbol symbol : symbols) {
                symbolNodes.addObject()
                        .put("name", symbol.name())
                        .put("type", symbol.type().name())
                        .put("detail", symbol.detail());
            }
            String content = "编辑器文档 " + (document == null ? 0 : document.length()) + " 字符，工程符号 "
                    + symbols.size() + " 个" + (data.has("selection") ? "，当前有选区" : "，当前无选区");
            return new ToolResult(ToolResult.Status.OK, content, data, null);
        } catch (EditorBridgeException ex) {
            return new ToolResult(ToolResult.Status.FAILED,
                    ex.code() + ": " + ex.getMessage(), null, "EDITOR_UNAVAILABLE");
        } catch (RuntimeException ex) {
            return new ToolResult(ToolResult.Status.FAILED, PsdAgentTool.message(ex), null, "EDITOR_UNAVAILABLE");
        }
    }
}
