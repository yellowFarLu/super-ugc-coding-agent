package com.dimension.codeassistant.knowledge.governance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Task 5：K2 知识治理只读服务，消费 wiki-Agent 既有治理接口。
 * <ul>
 *   <li>{@code GET {baseUrl}/api/conflicts?status=DETECTED} → 冲突列表，每条附加
 *       recommendedResolution=KEEP_BOTH + annotation=CONFLICT；</li>
 *   <li>{@code GET {baseUrl}/api/metrics/aggregation?refresh=true} → 取 {@code staleKnowledge}
 *       并按 staleScore 降序返回。</li>
 * </ul>
 * 与 {@code RestKnowledgeClient} 同口径：任何网络/超时/非 2xx/解析失败 → 降级空列表
 * （degraded=true），不抛错阻断 Agent。wiki-Agent 的 /api/* 当前不强制 token，仍带上
 * Authorization 以便后续收口鉴权时无需改调用方。
 */
@Component
public class GovernanceService {

    private static final Logger log = LoggerFactory.getLogger(GovernanceService.class);

    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final String token;
    private final int timeoutSeconds;
    private final HttpClient httpClient;

    public GovernanceService(
            ObjectMapper objectMapper,
            @Value("${assistant.knowledge.base-url:}") String baseUrl,
            @Value("${assistant.knowledge.token:}") String token,
            @Value("${assistant.knowledge.timeout-seconds:5}") int timeoutSeconds) {
        this.objectMapper = objectMapper;
        this.baseUrl = normalize(baseUrl);
        this.token = token == null ? "" : token;
        this.timeoutSeconds = timeoutSeconds <= 0 ? 5 : timeoutSeconds;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(this.timeoutSeconds, 3)))
                .build();
    }

    public GovernanceItems<ConflictItem> conflicts() {
        if (baseUrl.isEmpty()) {
            return GovernanceItems.degraded("assistant.knowledge.base-url 未配置");
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(baseUrl + "/api/conflicts?status=DETECTED"))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + token)
                    .GET()
                    .build();
            HttpResponse<String> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("governance conflicts returned {}", response.statusCode());
                return GovernanceItems.degraded("wiki-Agent conflicts HTTP " + response.statusCode());
            }
            return parseConflicts(response.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return GovernanceItems.degraded("conflicts interrupted");
        } catch (Exception ex) {
            log.warn("governance conflicts call failed: {}", ex.toString());
            return GovernanceItems.degraded("conflicts: " + ex.getClass().getSimpleName());
        }
    }

    public GovernanceItems<StaleItem> stale() {
        if (baseUrl.isEmpty()) {
            return GovernanceItems.degraded("assistant.knowledge.base-url 未配置");
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(baseUrl + "/api/metrics/aggregation?refresh=true"))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + token)
                    .GET()
                    .build();
            HttpResponse<String> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("governance stale returned {}", response.statusCode());
                return GovernanceItems.degraded("wiki-Agent aggregation HTTP " + response.statusCode());
            }
            return parseStale(response.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return GovernanceItems.degraded("stale interrupted");
        } catch (Exception ex) {
            log.warn("governance stale call failed: {}", ex.toString());
            return GovernanceItems.degraded("stale: " + ex.getClass().getSimpleName());
        }
    }

    private GovernanceItems<ConflictItem> parseConflicts(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            List<ConflictItem> items = new ArrayList<>();
            if (root.isArray()) {
                for (JsonNode c : root) {
                    items.add(new ConflictItem(
                            c.path("id").isMissingNode() || c.path("id").isNull()
                                    ? null : c.path("id").asLong(),
                            text(c, "chunkIdA"),
                            text(c, "chunkIdB"),
                            c.path("similarity").isMissingNode() || c.path("similarity").isNull()
                                    ? null : c.path("similarity").asDouble(),
                            text(c, "domainTag"),
                            text(c, "subDomainTag"),
                            text(c, "status"),
                            text(c, "resolution"),
                            text(c, "resolutionHint"),
                            text(c, "source"),
                            instant(c, "detectedAt"),
                            ConflictItem.KEEP_BOTH,
                            ConflictItem.ANNOTATION_CONFLICT));
                }
            }
            return GovernanceItems.of(items);
        } catch (Exception ex) {
            log.warn("governance conflicts parse failed: {}", ex.toString());
            return GovernanceItems.degraded("conflicts parse: " + ex.getClass().getSimpleName());
        }
    }

    private GovernanceItems<StaleItem> parseStale(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            List<StaleItem> items = new ArrayList<>();
            for (JsonNode s : root.path("staleKnowledge")) {
                items.add(new StaleItem(
                        text(s, "chunkId"),
                        text(s, "docId"),
                        text(s, "domainTag"),
                        text(s, "subDomainTag"),
                        text(s, "createdBy"),
                        instant(s, "createdAt"),
                        s.path("recentRetrievals").asLong(0L),
                        s.path("staleScore").asDouble(0.0)));
            }
            items.sort(Comparator.comparingDouble(StaleItem::staleScore).reversed());
            return GovernanceItems.of(items);
        } catch (Exception ex) {
            log.warn("governance stale parse failed: {}", ex.toString());
            return GovernanceItems.degraded("stale parse: " + ex.getClass().getSimpleName());
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asText();
    }

    private static Instant instant(JsonNode node, String field) {
        String raw = text(node, field);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(raw);
        } catch (Exception ex) {
            return null;
        }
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
