package com.dimension.codeassistant.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Task 2：调用 wiki-Agent 只读检索 REST 的真实 HTTP 客户端。
 * <p>
 * 契约：{@code POST {baseUrl}/knowledge/retrieve}，Bearer token 鉴权，
 * 请求体 {@code {query, version, domain, topK}}。
 * 任何网络/超时/非 2xx 失败都返回 {@link KnowledgeResult#degraded()}，不抛错阻断 Agent。
 */
@Component
public class RestKnowledgeClient {

    private static final Logger log = LoggerFactory.getLogger(RestKnowledgeClient.class);

    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final String token;
    private final int timeoutSeconds;
    private final int maxChars;
    private final HttpClient httpClient;

    public RestKnowledgeClient(
            ObjectMapper objectMapper,
            @Value("${assistant.knowledge.base-url:}") String baseUrl,
            @Value("${assistant.knowledge.token:}") String token,
            @Value("${assistant.knowledge.timeout-seconds:5}") int timeoutSeconds,
            @Value("${assistant.knowledge.max-chars:4000}") int maxChars) {
        this.objectMapper = objectMapper;
        this.baseUrl = normalize(baseUrl);
        this.token = token == null ? "" : token;
        this.timeoutSeconds = timeoutSeconds <= 0 ? 5 : timeoutSeconds;
        this.maxChars = maxChars <= 0 ? 4000 : maxChars;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(this.timeoutSeconds, 3)))
                .build();
    }

    public KnowledgeResult search(KnowledgeQuery query) {
        if (query == null || baseUrl.isEmpty()) {
            return KnowledgeResult.degraded();
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("query", query.query());
            body.put("version", query.version());
            body.put("domain", query.domain());
            body.put("topK", query.topK());
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/knowledge/retrieve"))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("knowledge rest returned {} for query={}", response.statusCode(), query.query());
                return KnowledgeResult.degraded();
            }
            KnowledgeResult result = parse(response.body());
            if (!result.isDegraded()) {
                log.info("knowledge rest succeeded sources={} contextChars={} confidence={} query={}",
                        result.sources().size(), result.context() == null ? 0 : result.context().length(),
                        result.confidence(), query.query());
            }
            return result;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return KnowledgeResult.degraded();
        } catch (Exception ex) {
            log.warn("knowledge rest call failed: {}", ex.toString());
            return KnowledgeResult.degraded();
        }
    }

    private KnowledgeResult parse(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            List<KnowledgeSource> sources = new ArrayList<>();
            for (JsonNode s : root.path("sources")) {
                sources.add(new KnowledgeSource(
                        s.path("index").asInt(0),
                        text(s, "docId"),
                        s.path("versionNo").asInt(0),
                        s.path("pageNo").isMissingNode() ? null : s.path("pageNo").asInt(),
                        truncate(text(s, "snippet")),
                        text(s, "artifactId"),
                        s.path("score").asDouble(0.0),
                        text(s, "filename")));
            }
            String context = truncate(joinChunks(root.path("chunks")));
            boolean conflict = root.path("conflict").asBoolean(false);
            String confidence = text(root, "confidence");
            if (confidence == null || confidence.isBlank()) {
                confidence = sources.isEmpty() ? KnowledgeResult.LOW
                        : (conflict ? KnowledgeResult.CONFLICT : KnowledgeResult.HIGH);
            }
            return new KnowledgeResult(sources, context, conflict, confidence);
        } catch (Exception ex) {
            log.warn("knowledge rest parse failed: {}", ex.toString());
            return KnowledgeResult.degraded();
        }
    }

    private String joinChunks(JsonNode chunks) {
        if (chunks == null || !chunks.isArray() || chunks.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (JsonNode c : chunks) {
            if (c.isTextual()) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(c.asText());
            }
        }
        return sb.toString();
    }

    private String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= maxChars ? s : s.substring(0, maxChars);
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asText();
    }

    private static String normalize(String url) {
        if (url == null) {
            return "";
        }
        String u = url.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }
}
