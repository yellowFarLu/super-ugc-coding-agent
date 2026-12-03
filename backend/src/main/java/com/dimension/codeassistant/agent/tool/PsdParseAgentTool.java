package com.dimension.codeassistant.agent.tool;

import com.dimension.codeassistant.psd.PsdParseException;
import com.dimension.codeassistant.psd.PsdParseOptions;
import com.dimension.codeassistant.psd.PsdPipeline;
import com.dimension.codeassistant.psd.PsdPreviewService;
import com.dimension.codeassistant.psd.PsdResult;
import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * PSD 只读解析工具：只包装 {@link PsdPipeline} 与 {@link PsdPreviewService}，
 * 不生成 UI、不写编辑器，因此不要求产品文档确认。
 */
@Component
public class PsdParseAgentTool implements AgentTool {

    public static final String NAME = "psd_parse";

    private static final String DESCRIPTION = "解析本地 .psd 文件并返回图层分类与逐层预览，不写编辑器；只读。";
    private static final String SCHEMA = """
            {"type":"object","additionalProperties":false,
             "properties":{"path":{"type":"string","minLength":1}},
             "required":["path"]}
            """;

    private final PsdPipeline psdPipeline;
    private final PsdPreviewService psdPreviewService;
    private final ObjectMapper objectMapper;
    private final JsonNode inputSchema;

    public PsdParseAgentTool(PsdPipeline psdPipeline, PsdPreviewService psdPreviewService,
                             ToolRegistry toolRegistry, ObjectMapper objectMapper) {
        this.psdPipeline = psdPipeline;
        this.psdPreviewService = psdPreviewService;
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
        return Duration.ofSeconds(60);
    }

    @Override
    public ToolResult execute(ToolCommand command, ToolExecutionContext context) {
        try {
            Path path = Path.of(PsdAgentTool.text(command.arguments(), "path"));
            PsdResult parsed = psdPipeline.parse(path, PsdParseOptions.DEFAULT);
            PsdPreviewService.PreviewBatch previews = psdPreviewService.create(path, parsed);
            PsdResult result = parsed.withPreviews(previews.documentId(), previews.previews());
            String content = "PSD 解析完成：" + result.width() + "x" + result.height()
                    + "，图层 " + result.layerCount() + " 个，预览 " + result.previews().size() + " 张"
                    + (result.degraded() ? "；部分结果降级：" + result.degradedReason() : "");
            return new ToolResult(ToolResult.Status.OK, content,
                    objectMapper.valueToTree(result), null);
        } catch (PsdParseException ex) {
            return new ToolResult(ToolResult.Status.FAILED, ex.getMessage(), null, "PSD_PARSE_FAILED");
        } catch (IOException ex) {
            return new ToolResult(ToolResult.Status.FAILED, "PSD 预览生成失败: " + ex.getMessage(), null,
                    "PSD_PREVIEW_FAILED");
        } catch (RuntimeException ex) {
            return new ToolResult(ToolResult.Status.FAILED, PsdAgentTool.message(ex), null, "PSD_PARSE_FAILED");
        }
    }
}
