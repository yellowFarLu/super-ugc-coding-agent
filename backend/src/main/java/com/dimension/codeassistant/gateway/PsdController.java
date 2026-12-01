package com.dimension.codeassistant.gateway;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.dimension.codeassistant.observability.Digests;
import com.dimension.codeassistant.observability.EventPublisher;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.observability.TraceEvent;
import com.dimension.codeassistant.psd.PsdGenerateResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.dimension.codeassistant.psd.PsdParseException;
import com.dimension.codeassistant.psd.PsdParseOptions;
import com.dimension.codeassistant.psd.PsdPipeline;
import com.dimension.codeassistant.psd.PsdPreviewService;
import com.dimension.codeassistant.psd.PsdResult;
import com.dimension.codeassistant.psd.PsdUiService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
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
 *  - /parse     上传 .psd → 解析图层分类（仅元数据）
 *  - /generate-ui 上传 .psd + 选中图层 → 切图导出 PNG → 生成 ac.* JavaScript → 回写编辑器
 */
@RestController
@RequestMapping("/api/psd")
public class PsdController {

    private static final long MAX_PSD_BYTES = 50L * 1024 * 1024;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final PsdPipeline psdPipeline;
    private final PsdPreviewService psdPreviewService;
    private final PsdUiService psdUiService;
    private final EventPublisher eventPublisher;

    public PsdController(PsdPipeline psdPipeline, PsdPreviewService psdPreviewService, PsdUiService psdUiService,
                         EventPublisher eventPublisher) {
        this.psdPipeline = psdPipeline;
        this.psdPreviewService = psdPreviewService;
        this.psdUiService = psdUiService;
        this.eventPublisher = eventPublisher;
    }

    @PostMapping("/parse")
    public ResponseEntity<PsdResult> parse(@RequestParam("file") MultipartFile file,
                                           @RequestParam(value = "sessionId", required = false) String sessionId)
            throws IOException {
        if (file == null || file.isEmpty() || file.getSize() > MAX_PSD_BYTES) {
            return ResponseEntity.badRequest().build();
        }
        long startedAt = System.nanoTime();
        Path temp = Files.createTempFile("psd-", ".psd");
        try {
            file.transferTo(temp);
            PsdResult parsed = psdPipeline.parse(temp, PsdParseOptions.DEFAULT);
            PsdPreviewService.PreviewBatch previews = psdPreviewService.create(temp, parsed);
            PsdResult result = parsed.withPreviews(previews.documentId(), previews.previews());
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
    public ResponseEntity<PsdGenerateResult> generateUi(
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
            PsdGenerateResult result = psdUiService.generate(temp, parseIndices(indices), assetDirectory,
                    parseTypeOverrides(typeOverrides));
            publish(sessionId, "PSD_GENERATE_UI", "generate_ui", elapsedMs(startedAt),
                    Digests.sha256Prefix(file.getOriginalFilename() + ":" + file.getSize() + ":" + indices),
                    Digests.sha256Prefix(result.generatedCode()));
            return ResponseEntity.ok(result);
        } finally {
            Files.deleteIfExists(temp);
        }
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
            return OBJECT_MAPPER.readValue(typeOverrides, new TypeReference<>() {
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
