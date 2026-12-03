package com.dimension.codeassistant.memory.history;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class OpenAiCompatibleEmbeddingClient implements EmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleEmbeddingClient.class);

    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final int timeoutSeconds;
    private final HttpClient httpClient;

    public OpenAiCompatibleEmbeddingClient(
            ObjectMapper objectMapper,
            @Value("${assistant.memory.history.embedding.base-url:}") String baseUrl,
            @Value("${assistant.memory.history.embedding.api-key:}") String apiKey,
            @Value("${assistant.memory.history.embedding.model:text-embedding-v4}") String model,
            @Value("${assistant.memory.history.embedding.timeout-seconds:5}") int timeoutSeconds) {
        this.objectMapper = objectMapper;
        this.baseUrl = normalize(baseUrl);
        this.apiKey = apiKey == null ? "" : apiKey;
        this.model = model;
        this.timeoutSeconds = timeoutSeconds <= 0 ? 5 : timeoutSeconds;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(this.timeoutSeconds, 3)))
                .build();
    }

    @Override
    public float[] embed(String text) {
        if (baseUrl.isEmpty() || text == null || text.isBlank()) {
            return new float[0];
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("input", text);
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + "/embeddings"))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body), StandardCharsets.UTF_8));
            if (!apiKey.isBlank()) {
                builder.header("Authorization", "Bearer " + apiKey);
            }
            HttpResponse<String> response = httpClient.send(
                    builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("embedding endpoint returned HTTP {}", response.statusCode());
                return new float[0];
            }
            return readVector(response.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new float[0];
        } catch (Exception ex) {
            log.warn("embedding request failed: {}", ex.toString());
            return new float[0];
        }
    }

    private float[] readVector(String json) throws Exception {
        JsonNode embedding = objectMapper.readTree(json).path("data").path(0).path("embedding");
        if (!embedding.isArray() || embedding.isEmpty()) {
            return new float[0];
        }
        float[] vector = new float[embedding.size()];
        for (int i = 0; i < embedding.size(); i++) {
            JsonNode value = embedding.get(i);
            if (!value.isNumber() || !Float.isFinite(value.floatValue())) {
                return new float[0];
            }
            vector[i] = value.floatValue();
        }
        return vector;
    }

    private static String normalize(String url) {
        if (url == null) {
            return "";
        }
        String normalized = url.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }
}
