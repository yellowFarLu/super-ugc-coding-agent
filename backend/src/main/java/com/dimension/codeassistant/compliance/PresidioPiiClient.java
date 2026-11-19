package com.dimension.codeassistant.compliance;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

/**
 * 真实 Presidio analyzer/anonymizer 客户端。服务不可用时返回 empty，
 * 由网关走生产降级（正则）并记录 degraded，绝不用桩替代。
 */
@Component
public class PresidioPiiClient {

    private static final List<String> ENTITIES = List.of(
            "PHONE_NUMBER", "EMAIL_ADDRESS", "CREDIT_CARD", "IP_ADDRESS", "PERSON", "ID_CARD");

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final String analyzerUrl;
    private final String anonymizerUrl;
    private final Duration timeout;

    public PresidioPiiClient(
            ObjectMapper objectMapper,
            @Value("${assistant.compliance.presidio.analyzer-url:http://127.0.0.1:3000/analyze}") String analyzerUrl,
            @Value("${assistant.compliance.presidio.anonymizer-url:http://127.0.0.1:3001/anonymize}") String anonymizerUrl,
            @Value("${assistant.compliance.presidio.timeout-ms:500}") long timeoutMs) {
        this.objectMapper = objectMapper;
        this.analyzerUrl = analyzerUrl;
        this.anonymizerUrl = anonymizerUrl;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    /**
     * @return 脱敏后的文本；Presidio 不可用或响应异常时返回 empty
     */
    public Optional<String> anonymize(String text) {
        try {
            String analyzeBody = objectMapper.writeValueAsString(Map.of(
                    "text", text,
                    "language", "zh",
                    "entities", ENTITIES));
            HttpResponse<String> analyzed = post(analyzerUrl, analyzeBody);
            if (analyzed.statusCode() != 200) {
                return Optional.empty();
            }
            JsonNode results = objectMapper.readTree(analyzed.body());
            if (!results.isArray()) {
                return Optional.empty();
            }
            String anonymizeBody = objectMapper.writeValueAsString(Map.of(
                    "text", text,
                    "analyzer_results", results));
            HttpResponse<String> anonymized = post(anonymizerUrl, anonymizeBody);
            if (anonymized.statusCode() != 200) {
                return Optional.empty();
            }
            JsonNode node = objectMapper.readTree(anonymized.body());
            return Optional.of(node.path("text").asText(text));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private HttpResponse<String> post(String url, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
