package com.dimension.codeassistant.memory.historical;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * DashScope OpenAI 兼容模式 /embeddings 实现（与 {@code OpenAiCompatibleModelClient} 同风格）。
 * 无密钥、未启用或调用失败时返回 empty，由上层降级，不阻断主链路（设计稿 4.4.7）。
 */
@Component
public class DashScopeEmbeddingProvider implements EmbeddingProvider {

    private static final Logger log = LoggerFactory.getLogger(DashScopeEmbeddingProvider.class);

    private final boolean enabled;
    private final String model;
    private final String baseUrl;
    private final String apiKey;
    private final int timeoutSeconds;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    public DashScopeEmbeddingProvider(
            @Value("${assistant.memory.embedding.enabled:true}") boolean enabled,
            @Value("${assistant.memory.embedding.model:text-embedding-v3}") String model,
            @Value("${assistant.memory.embedding.base-url:https://dashscope.aliyuncs.com/compatible-mode/v1}") String baseUrl,
            @Value("${assistant.memory.embedding.api-key:${DASHSCOPE_API_KEY:}}") String apiKey,
            @Value("${assistant.memory.embedding.timeout-seconds:30}") int timeoutSeconds) {
        this.enabled = enabled;
        this.model = model;
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
        this.apiKey = apiKey == null ? "" : apiKey;
        this.timeoutSeconds = timeoutSeconds;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                .build();
    }

    @Override
    public boolean isAvailable() {
        return enabled && !apiKey.isBlank();
    }

    @Override
    public Optional<float[]> embed(String text) {
        if (!isAvailable() || text == null || text.isBlank()) {
            return Optional.empty();
        }
        try {
            String json = objectMapper.writeValueAsString(Map.of("model", model, "input", text));
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/embeddings"))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("embedding http {} degraded: {}", response.statusCode(),
                        response.body() == null ? "" : response.body().substring(0, Math.min(200, response.body().length())));
                return Optional.empty();
            }
            JsonNode embedding = objectMapper.readTree(response.body()).path("data").path(0).path("embedding");
            if (!embedding.isArray() || embedding.isEmpty()) {
                return Optional.empty();
            }
            float[] vector = new float[embedding.size()];
            for (int i = 0; i < vector.length; i++) {
                vector[i] = (float) embedding.get(i).asDouble();
            }
            return Optional.of(vector);
        } catch (Exception ex) {
            log.warn("embedding degraded: {}", ex.getMessage());
            return Optional.empty();
        }
    }
}
