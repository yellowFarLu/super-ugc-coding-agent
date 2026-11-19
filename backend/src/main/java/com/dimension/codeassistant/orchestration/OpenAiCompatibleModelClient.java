package com.dimension.codeassistant.orchestration;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * OpenAI 兼容协议的模型客户端（默认 DashScope compatible-mode）。
 * 未配置密钥时明确失败，绝不返回桩响应。
 */
@Component
public class OpenAiCompatibleModelClient implements ModelClient {

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String baseUrl;
    private final String model;
    private final String apiKey;
    private final Duration timeout;

    public OpenAiCompatibleModelClient(
            ObjectMapper objectMapper,
            @Value("${assistant.model.base-url:https://dashscope.aliyuncs.com/compatible-mode/v1}") String baseUrl,
            @Value("${assistant.model.name:qwen-plus}") String model,
            @Value("${assistant.model.api-key:${DASHSCOPE_API_KEY:}}") String apiKey,
            @Value("${assistant.model.timeout-seconds:60}") int timeoutSeconds) {
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.model = model;
        this.apiKey = apiKey;
        this.timeout = Duration.ofSeconds(timeoutSeconds);
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @Override
    public String complete(String prompt) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new ModelUnavailableException("MODEL_NOT_CONFIGURED", "model api key is not configured", null);
        }
        try {
            String body = objectMapper.writeValueAsString(objectMapper.createObjectNode()
                    .put("model", model)
                    .put("temperature", 0.2)
                    .set("messages", objectMapper.createArrayNode()
                            .add(objectMapper.createObjectNode()
                                    .put("role", "user")
                                    .put("content", prompt))));
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ModelUnavailableException("MODEL_HTTP_" + response.statusCode(),
                        "model endpoint returned " + response.statusCode(), null);
            }
            JsonNode root = objectMapper.readTree(response.body());
            JsonNode content = root.path("choices").path(0).path("message").path("content");
            if (content.isMissingNode() || content.isNull()) {
                throw new ModelUnavailableException("MODEL_EMPTY_RESPONSE", "model returned no content", null);
            }
            return content.asText();
        } catch (ModelUnavailableException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ModelUnavailableException("MODEL_INTERRUPTED", "model call interrupted", ex);
        } catch (Exception ex) {
            throw new ModelUnavailableException("MODEL_CALL_FAILED", "model call failed", ex);
        }
    }
}
