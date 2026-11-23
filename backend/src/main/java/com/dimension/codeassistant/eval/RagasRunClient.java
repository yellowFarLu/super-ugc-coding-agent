package com.dimension.codeassistant.eval;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 读取 wiki-Agent 最近一次 RAGAS 运行。任何不可达/无记录都返回 run=null 并给出原因，
 * 由调用方决定 REPORT_ONLY，绝不伪造分数。
 */
@Component
public class RagasRunClient {

    private static final Logger log = LoggerFactory.getLogger(RagasRunClient.class);

    /**
     * @param run    最近一次运行；null 表示未配置、不可达或无记录
     * @param reason run 为 null 时的具体原因
     */
    public record LatestRun(EvalRun run, String reason) {
    }

    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final String token;
    private final int timeoutSeconds;
    private final HttpClient httpClient;

    public RagasRunClient(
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

    public boolean configured() {
        return !baseUrl.isEmpty();
    }

    public LatestRun latest() {
        if (!configured()) {
            return new LatestRun(null, "assistant.knowledge.base-url 未配置");
        }
        try {
            String latestRunId = fetchLatestRunId();
            if (latestRunId == null) {
                return new LatestRun(null, "wiki-Agent 无 RAGAS 运行记录");
            }
            return new LatestRun(fetchRun(latestRunId), null);
        } catch (Exception ex) {
            log.warn("ragas run fetch failed: {}", ex.toString());
            return new LatestRun(null, "评测取数失败: " + ex.getClass().getSimpleName());
        }
    }

    private String fetchLatestRunId() throws Exception {
        JsonNode runs = readJson(baseUrl + "/api/metrics/ragas/runs");
        if (runs == null || !runs.isArray() || runs.isEmpty()) {
            return null;
        }
        String id = text(runs.get(0), "runId");
        return (id == null || id.isBlank()) ? null : id;
    }

    private EvalRun fetchRun(String runId) throws Exception {
        JsonNode root = readJson(baseUrl + "/api/metrics/ragas/runs/" + runId);
        JsonNode run = root == null ? null : root.path("run");
        if (run == null || run.isMissingNode()) {
            return new EvalRun(runId, EvalRun.STATUS_EMPTY, 0,
                    new EvalMetrics(null, null, null, null, null, null));
        }
        String status = text(run, "status");
        int sampleCount = run.path("sampleCount").asInt(0);
        EvalMetrics metrics = new EvalMetrics(
                dbl(run, "faithfulness", "faithfulness"),
                dbl(run, "answerRelevancy", "answer_relevancy"),
                dbl(run, "contextPrecision", "context_precision"),
                dbl(run, "contextRecall", "context_recall"),
                dbl(run, "factualCorrectness", "factual_correctness"),
                dbl(run, "semanticSimilarity", "semantic_similarity"));
        return new EvalRun(runId, status, sampleCount, metrics);
    }

    private JsonNode readJson(String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();
        HttpResponse<String> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            log.warn("ragas fetch {} returned {}", url, response.statusCode());
            return null;
        }
        return objectMapper.readTree(response.body());
    }

    private static Double dbl(JsonNode node, String camelKey, String snakeKey) {
        JsonNode v = node.path(camelKey);
        if (v.isMissingNode() || v.isNull()) {
            v = node.path(snakeKey);
        }
        return (v.isMissingNode() || v.isNull()) ? null : v.asDouble();
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return (v.isMissingNode() || v.isNull()) ? null : v.asText();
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
