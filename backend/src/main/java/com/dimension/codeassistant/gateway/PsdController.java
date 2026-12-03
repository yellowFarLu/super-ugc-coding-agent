package com.dimension.codeassistant.gateway;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.dimension.codeassistant.agent.runtime.DirectUserActionAdapter;
import com.dimension.codeassistant.agent.runtime.StartTask;
import com.dimension.codeassistant.agent.tool.PsdAgentTool;
import com.dimension.codeassistant.agent.tool.PsdParseAgentTool;
import com.dimension.codeassistant.agent.tool.ToolCommand;
import com.dimension.codeassistant.agent.tool.ToolGateway;
import com.dimension.codeassistant.agent.tool.ToolResult;
import com.dimension.codeassistant.observability.Digests;
import com.dimension.codeassistant.observability.EventPublisher;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.observability.TraceEvent;
import com.dimension.codeassistant.psd.PsdGenerateResult;
import com.dimension.codeassistant.psd.PsdParseException;
import com.dimension.codeassistant.psd.PsdPreviewService;
import com.dimension.codeassistant.psd.PsdResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * PSD 转 UI 入口：
 *  - /parse     上传 .psd → 解析图层分类（仅元数据，只读工具，不需要产品文档确认）
 *  - /generate-ui 上传 .psd + 选中图层 → 切图导出 PNG → 生成 ac.* JavaScript → 回写编辑器
 * 两个入口都只做参数校验、异常投影与 {@link DirectUserActionAdapter} 调用，业务在 PSD 工具与现有 Service 内。
 */
@RestController
@RequestMapping("/api/psd")
public class PsdController {

    private static final long MAX_PSD_BYTES = 50L * 1024 * 1024;
    private static final ObjectMapper TYPE_MAPPER = new ObjectMapper();
    /** PSD 入口的 sessionId 是可选参数；缺省时使用稳定的合成会话标识承载直接动作任务。 */
    private static final String DIRECT_SESSION = "direct-psd";

    private final DirectUserActionAdapter adapter;
    private final PsdPreviewService psdPreviewService;
    private final EventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    public PsdController(DirectUserActionAdapter adapter, PsdPreviewService psdPreviewService,
                         EventPublisher eventPublisher, ObjectMapper objectMapper) {
        this.adapter = adapter;
        this.psdPreviewService = psdPreviewService;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/parse")
    public ResponseEntity<?> parse(@RequestParam("file") MultipartFile file,
                                   @RequestParam(value = "sessionId", required = false) String sessionId)
            throws IOException {
        if (file == null || file.isEmpty() || file.getSize() > MAX_PSD_BYTES) {
            return ResponseEntity.badRequest().build();
        }
        long startedAt = System.nanoTime();
        Path temp = Files.createTempFile("psd-", ".psd");
        try {
            file.transferTo(temp);
            ToolResult tool = execute(PsdParseAgentTool.NAME, sessionId, "直接提交 PSD 解析",
                    objectMapper.createObjectNode().put("path", temp.toString()));
            if (tool.status() != ToolResult.Status.OK) {
                return psdError(tool);
            }
            PsdResult result = objectMapper.treeToValue(tool.structuredData(), PsdResult.class);
            publish(sessionId, "PSD_PARSE", "parse", elapsedMs(startedAt),
                    Digests.sha256Prefix(file.getOriginalFilename() + ":" + file.getSize()),
                    Digests.sha256Prefix(result.documentId()));
            return ResponseEntity.ok(result);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @GetMapping("/previews/{documentId}/{index}")
    public ResponseEntity<Resource> preview(@PathVariable String documentId, @PathVariable int index) {
        Path path = psdPreviewService.previewPath(documentId, index);
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .body(new FileSystemResource(path));
    }

    @PostMapping("/generate-ui")
    public ResponseEntity<?> generateUi(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "indices", required = false) String indices,
            @RequestParam(value = "assetDirectory", required = false) String assetDirectory,
            @RequestParam(value = "typeOverrides", required = false) String typeOverrides,
            @RequestParam(value = "sessionId", required = false) String sessionId) throws IOException {
        if (file == null || file.isEmpty() || file.getSize() > MAX_PSD_BYTES) {
            return ResponseEntity.badRequest().build();
        }
        long startedAt = System.nanoTime();
        Path temp = Files.createTempFile("psd-", ".psd");
        try {
            file.transferTo(temp);
            ObjectNode arguments = objectMapper.createObjectNode().put("path", temp.toString());
            List<Integer> layerIndices = parseIndices(indices);
            if (layerIndices != null) {
                ArrayNode array = arguments.putArray("indices");
                layerIndices.forEach(array::add);
            }
            if (assetDirectory != null) {
                arguments.put("assetDirectory", assetDirectory);
            }
            Map<Integer, String> overrides = parseTypeOverrides(typeOverrides);
            if (!overrides.isEmpty()) {
                ObjectNode overrideNode = arguments.putObject("typeOverrides");
                overrides.forEach((key, value) -> overrideNode.put(String.valueOf(key), value));
            }
            ToolResult tool = execute(PsdAgentTool.NAME, sessionId, "直接提交 PSD 转 UI", arguments);
            if (tool.status() != ToolResult.Status.OK) {
                return psdError(tool);
            }
            PsdGenerateResult result = objectMapper.treeToValue(tool.structuredData(), PsdGenerateResult.class);
            publish(sessionId, "PSD_GENERATE_UI", "generate_ui", elapsedMs(startedAt),
                    Digests.sha256Prefix(file.getOriginalFilename() + ":" + file.getSize() + ":" + indices),
                    Digests.sha256Prefix(result.generatedCode()));
            return ResponseEntity.ok(result);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private ToolResult execute(String toolName, String sessionId, String message, ObjectNode arguments) {
        String session = sessionId == null || sessionId.isBlank() ? DIRECT_SESSION : sessionId;
        return adapter.executeWithResult(
                new StartTask(session, toolName, message, null, null, null, null, null),
                new ToolCommand(null, "direct", arguments),
                (event, payload) -> true).toolResult();
    }

    private ResponseEntity<Map<String, String>> psdError(ToolResult tool) {
        String code = tool.errorCode();
        if ("PSD_PARSE_FAILED".equals(code) || ToolGateway.INVALID_ARGUMENTS.equals(code)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "PSD_PARSE_FAILED", "message", text(tool.content())));
        }
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", code == null ? "PSD_FAILED" : code, "message", text(tool.content())));
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    private void publish(String sessionId, String stage, String method, long durationMs,
                         String inputDigest, String outputDigest) {
        String traceId = TraceContext.traceId();
        if (eventPublisher == null || traceId == null || sessionId == null || sessionId.isBlank()) {
            return;
        }
        eventPublisher.publish(new TraceEvent(
                newId(), traceId, sessionId, newId(), stage, method,
                inputDigest, outputDigest, durationMs, "OK", null));
    }

    private static long elapsedMs(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static List<Integer> parseIndices(String indices) {
        if (indices == null) {
            return null;
        }
        if (indices.isBlank()) {
            return List.of();
        }
        List<Integer> out = new ArrayList<>();
        try {
            for (String part : indices.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    out.add(Integer.parseInt(trimmed));
                }
            }
            return out;
        } catch (NumberFormatException ex) {
            throw new PsdParseException("Invalid layer indices: " + indices, ex);
        }
    }

    private static Map<Integer, String> parseTypeOverrides(String typeOverrides) {
        if (typeOverrides == null || typeOverrides.isBlank()) {
            return Map.of();
        }
        try {
            return TYPE_MAPPER.readValue(typeOverrides, new TypeReference<>() {
            });
        } catch (JsonProcessingException ex) {
            throw new PsdParseException("Invalid type overrides JSON", ex);
        }
    }

    @ExceptionHandler(PsdParseException.class)
    public ResponseEntity<Map<String, String>> handlePsdError(PsdParseException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", "PSD_PARSE_FAILED", "message", ex.getMessage()));
    }
}
