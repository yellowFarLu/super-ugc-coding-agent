package com.dimension.codeassistant.orchestration;

import com.dimension.codeassistant.agent.model.AgentActionParser;
import com.dimension.codeassistant.agent.model.AgentModelRequest;
import com.dimension.codeassistant.agent.model.AgentModelResponse;
import com.dimension.codeassistant.agent.tool.ToolSchema;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * OpenAI 兼容协议的模型客户端（默认 DashScope compatible-mode）。
 * 未配置密钥时明确失败，绝不返回桩响应。
 * 传入 imageDataUrl（data: URL）时自动切换到视觉模型并以多模态 content 数组发送。
 * 同时支持一次性补全与 SSE 流式补全，两者走同一份请求体构造，避免协议漂移。
 */
@Component
public class OpenAiCompatibleModelClient implements ModelClient {

    private final ObjectMapper objectMapper;
    private final AgentActionParser actionParser;
    private final HttpClient httpClient;
    private final String baseUrl;
    private final String model;
    private final String visionModel;
    private final String apiKey;
    private final Duration timeout;
    private final BigDecimal textInputPrice;
    private final BigDecimal textOutputPrice;
    private final BigDecimal visionInputPrice;
    private final BigDecimal visionOutputPrice;

    public OpenAiCompatibleModelClient(
            ObjectMapper objectMapper,
            @Value("${assistant.model.base-url:https://dashscope.aliyuncs.com/compatible-mode/v1}") String baseUrl,
            @Value("${assistant.model.name:qwen-plus}") String model,
            @Value("${assistant.model.vision-name:qwen3-vl-plus}") String visionModel,
            @Value("${assistant.model.api-key:${DASHSCOPE_API_KEY:}}") String apiKey,
            @Value("${assistant.model.timeout-seconds:60}") int timeoutSeconds,
            @Value("${assistant.model.pricing.text.input-yuan-per-million:0.8}") BigDecimal textInputPrice,
            @Value("${assistant.model.pricing.text.output-yuan-per-million:2}") BigDecimal textOutputPrice,
            @Value("${assistant.model.pricing.vision.input-yuan-per-million:3}") BigDecimal visionInputPrice,
            @Value("${assistant.model.pricing.vision.output-yuan-per-million:30}") BigDecimal visionOutputPrice) {
        this.objectMapper = objectMapper;
        this.actionParser = new AgentActionParser(objectMapper);
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.model = model;
        this.visionModel = visionModel;
        this.apiKey = apiKey;
        this.timeout = Duration.ofSeconds(timeoutSeconds);
        this.textInputPrice = textInputPrice;
        this.textOutputPrice = textOutputPrice;
        this.visionInputPrice = visionInputPrice;
        this.visionOutputPrice = visionOutputPrice;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @Override
    public ModelClient.Completion complete(String prompt) {
        return complete(prompt, null);
    }

    @Override
    public ModelClient.Completion complete(String prompt, String imageDataUrl) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new ModelUnavailableException("MODEL_NOT_CONFIGURED", "model api key is not configured", null);
        }
        boolean hasImage = imageDataUrl != null && !imageDataUrl.isBlank();
        String useModel = hasImage ? visionModel : model;
        try {
            HttpRequest request = buildRequest(prompt, imageDataUrl, false);
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ModelUnavailableException("MODEL_HTTP_" + response.statusCode(),
                        "model endpoint returned " + response.statusCode()
                                + (hasImage ? " (vision model: " + useModel + ")" : ""), null);
            }
            JsonNode node = objectMapper.readTree(response.body());
            JsonNode content = node.path("choices").path(0).path("message").path("content");
            if (content.isMissingNode() || content.isNull()) {
                throw new ModelUnavailableException("MODEL_EMPTY_RESPONSE", "model returned no content", null);
            }
            return new ModelClient.Completion(content.asText(), readUsage(node, hasImage));
        } catch (ModelUnavailableException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ModelUnavailableException("MODEL_INTERRUPTED", "model call interrupted", ex);
        } catch (Exception ex) {
            throw new ModelUnavailableException("MODEL_CALL_FAILED", "model call failed", ex);
        }
    }

    @Override
    public AgentModelResponse completeActions(AgentModelRequest request) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new ModelUnavailableException("MODEL_NOT_CONFIGURED", "model api key is not configured", null);
        }
        boolean hasImage = request.imageDataUrl() != null && !request.imageDataUrl().isBlank();
        String useModel = hasImage ? visionModel : model;
        try {
            HttpRequest httpRequest = buildRequest(request.prompt(), request.imageDataUrl(), false,
                    actionTools(request.tools()));
            HttpResponse<String> response = httpClient.send(httpRequest,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ModelUnavailableException("MODEL_HTTP_" + response.statusCode(),
                        "model endpoint returned " + response.statusCode()
                                + (hasImage ? " (vision model: " + useModel + ")" : ""), null);
            }
            JsonNode root = objectMapper.readTree(response.body());
            JsonNode message = root.path("choices").path(0).path("message");
            return new AgentModelResponse(actionParser.parse(message, request.tools()), readUsage(root, hasImage));
        } catch (ModelUnavailableException ex) {
            throw ex;
        } catch (AgentActionParser.ParseException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ModelUnavailableException("MODEL_INTERRUPTED", "model call interrupted", ex);
        } catch (Exception ex) {
            throw new ModelUnavailableException("MODEL_CALL_FAILED", "model action call failed", ex);
        }
    }

    @Override
    public ModelClient.Completion completeStream(String prompt, String imageDataUrl, DeltaConsumer onDelta) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new ModelUnavailableException("MODEL_NOT_CONFIGURED", "model api key is not configured", null);
        }
        boolean hasImage = imageDataUrl != null && !imageDataUrl.isBlank();
        String useModel = hasImage ? visionModel : model;
        try {
            HttpRequest request = buildRequest(prompt, imageDataUrl, true);
            HttpResponse<Stream<String>> response = httpClient.send(request, HttpResponse.BodyHandlers.ofLines());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String detail;
                try (Stream<String> lines = response.body()) {
                    detail = lines.limit(20).collect(Collectors.joining("\n"));
                }
                throw new ModelUnavailableException("MODEL_HTTP_" + response.statusCode(),
                        "model endpoint returned " + response.statusCode()
                                + (hasImage ? " (vision model: " + useModel + ")" : "")
                                + (detail.isBlank() ? "" : ": " + detail), null);
            }
            StringBuilder content = new StringBuilder();
            ModelClient.Usage usage = null;
            try (Stream<String> lines = response.body()) {
                Iterator<String> iterator = lines.iterator();
                while (iterator.hasNext()) {
                    String line = iterator.next();
                    if (line == null || line.isEmpty() || line.startsWith(":")) {
                        continue; // 空行 / SSE 心跳注释
                    }
                    if (!line.startsWith("data:")) {
                        continue;
                    }
                    String payload = line.substring(5).trim();
                    if (payload.isEmpty()) {
                        continue;
                    }
                    if ("[DONE]".equals(payload)) {
                        break;
                    }
                    JsonNode node;
                    try {
                        node = objectMapper.readTree(payload);
                    } catch (Exception ignored) {
                        continue; // 非 JSON 心跳片段直接跳过
                    }
                    JsonNode error = node.path("error");
                    if (!error.isMissingNode() && !error.isNull()) {
                        throw new ModelUnavailableException("MODEL_STREAM_ERROR", error.toString(), null);
                    }
                    ModelClient.Usage chunkUsage = readUsage(node, hasImage);
                    if (chunkUsage != null) {
                        usage = chunkUsage;
                    }
                    JsonNode delta = node.path("choices").path(0).path("delta").path("content");
                    if (delta.isMissingNode() || delta.isNull()) {
                        continue; // 首个 chunk 只有 role，没有正文
                    }
                    String chunk = delta.asText();
                    if (chunk.isEmpty()) {
                        continue;
                    }
                    content.append(chunk);
                    if (!onDelta.onDelta(chunk)) {
                        break; // 调用方已不需要后续内容（如浏览器断连）
                    }
                }
            }
            if (content.length() == 0) {
                throw new ModelUnavailableException("MODEL_EMPTY_RESPONSE", "model returned no content", null);
            }
            return new ModelClient.Completion(content.toString(), usage);
        } catch (ModelUnavailableException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ModelUnavailableException("MODEL_INTERRUPTED", "model call interrupted", ex);
        } catch (Exception ex) {
            throw new ModelUnavailableException("MODEL_CALL_FAILED", "model stream call failed", ex);
        }
    }

    /** OpenAI 兼容响应的 usage 是唯一 Token 来源；成本仅按当前模型配置单价估算。 */
    private ModelClient.Usage readUsage(JsonNode root, boolean vision) {
        JsonNode usage = root.path("usage");
        if (usage.isMissingNode() || usage.isNull()) {
            return null;
        }
        Long inputTokens = readToken(usage, "prompt_tokens");
        Long outputTokens = readToken(usage, "completion_tokens");
        Long totalTokens = readToken(usage, "total_tokens");
        if (inputTokens == null && outputTokens == null && totalTokens == null) {
            return null;
        }
        BigDecimal cost = null;
        if (inputTokens != null && outputTokens != null) {
            BigDecimal inputPrice = vision ? visionInputPrice : textInputPrice;
            BigDecimal outputPrice = vision ? visionOutputPrice : textOutputPrice;
            cost = inputPrice.multiply(BigDecimal.valueOf(inputTokens))
                    .add(outputPrice.multiply(BigDecimal.valueOf(outputTokens)))
                    .divide(BigDecimal.valueOf(1_000_000L), 12, RoundingMode.HALF_UP);
        }
        return new ModelClient.Usage(inputTokens, outputTokens, totalTokens, cost);
    }

    private static Long readToken(JsonNode usage, String field) {
        return usage.hasNonNull(field) && usage.path(field).canConvertToLong() ? usage.path(field).asLong() : null;
    }

    private HttpRequest buildRequest(String prompt, String imageDataUrl, boolean stream) throws Exception {
        return buildRequest(prompt, imageDataUrl, stream, null);
    }

    private HttpRequest buildRequest(String prompt, String imageDataUrl, boolean stream,
                                     List<ToolSchema> tools) throws Exception {
        boolean hasImage = imageDataUrl != null && !imageDataUrl.isBlank();
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", hasImage ? visionModel : model);
        root.put("temperature", 0.2);
        root.put("stream", stream);
        if (stream) {
            root.putObject("stream_options").put("include_usage", true);
        }
        ArrayNode messages = root.putArray("messages");
        ObjectNode userMessage = messages.addObject();
        userMessage.put("role", "user");
        if (hasImage) {
            ArrayNode content = userMessage.putArray("content");
            content.addObject().put("type", "text").put("text", prompt);
            ObjectNode imageUrl = content.addObject().put("type", "image_url").putObject("image_url");
            imageUrl.put("url", imageDataUrl);
        } else {
            userMessage.put("content", prompt);
        }
        if (tools != null) {
            ArrayNode toolNodes = root.putArray("tools");
            for (ToolSchema tool : tools) {
                ObjectNode function = toolNodes.addObject().put("type", "function").putObject("function");
                function.put("name", tool.name());
                function.put("description", tool.description());
                function.set("parameters", tool.inputSchema());
            }
            root.put("tool_choice", "auto");
        }
        return HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Accept", stream ? "text/event-stream" : "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(root), StandardCharsets.UTF_8))
                .build();
    }

    private List<ToolSchema> actionTools(List<ToolSchema> gatewayTools) {
        Map<String, ToolSchema> merged = new LinkedHashMap<>();
        for (ToolSchema tool : controlTools()) {
            merged.put(tool.name(), tool);
        }
        if (gatewayTools != null) {
            for (ToolSchema tool : gatewayTools) {
                if (merged.containsKey(tool.name()) && !"knowledge_search".equals(tool.name())) {
                    continue;
                }
                merged.put(tool.name(), tool);
            }
        }
        return List.copyOf(merged.values());
    }

    private List<ToolSchema> controlTools() {
        ObjectNode askUser = objectMapper.createObjectNode()
                .put("type", "object")
                .put("additionalProperties", false);
        askUser.putObject("properties").putObject("question").put("type", "string");
        askUser.putArray("required").add("question");

        ObjectNode knowledgeSearch = objectMapper.createObjectNode()
                .put("type", "object")
                .put("additionalProperties", false);
        ObjectNode knowledgeProperties = knowledgeSearch.putObject("properties");
        knowledgeProperties.putObject("query").put("type", "string");
        knowledgeProperties.putObject("version").put("type", "string");
        knowledgeProperties.putObject("domain").put("type", "string");
        knowledgeProperties.putObject("topK").put("type", "integer");
        knowledgeSearch.putArray("required").add("query").add("version");

        ObjectNode presentDocument = objectMapper.createObjectNode()
                .put("type", "object")
                .put("additionalProperties", false);
        ObjectNode documentProperties = presentDocument.putObject("properties");
        documentProperties.putObject("markdown").put("type", "string");
        documentProperties.putObject("sources").put("type", "array").putObject("items").put("type", "object");
        documentProperties.putObject("assumptions").put("type", "array").putObject("items").put("type", "string");
        presentDocument.putArray("required").add("markdown");

        return List.of(
                new ToolSchema("ask_user", "向用户提出完成当前任务所必需的澄清问题", askUser),
                new ToolSchema("knowledge_search", "检索次元平台知识库，返回片段与来源", knowledgeSearch),
                new ToolSchema("present_product_document", "向用户展示需求产品文档并等待确认", presentDocument));
    }
}
