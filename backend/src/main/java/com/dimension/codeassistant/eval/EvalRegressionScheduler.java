package com.dimension.codeassistant.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Task 6：定时回归评测门禁调度器。
 * <p>
 * 从 wiki-Agent 取最新一次 RAGAS 运行（六项指标的数据源），构造 {@link EvalRun} 交
 * {@link EvalGate} 判定，并把裁决写入日志供出口评审取证。任何上游异常都只 warn，不抛错、
 * 不影响 Agent 主链路。
 * <p>
 * 调度默认<b>禁用</b>：{@code assistant.eval.gate.cron=-} 时本 Bean 不创建（无 @Scheduled 注册）；
 * 运维显式配置真实 cron（如 {@code 0 0 2 * * *}）后才触发。基线阈值同样默认空 → REPORT_ONLY，
 * 拿到首轮夜跑真实分数后再配置。
 */
@Component
@ConditionalOnExpression("!'${assistant.eval.gate.cron:-}'.trim().equals('-')")
public class EvalRegressionScheduler {

    private static final Logger log = LoggerFactory.getLogger(EvalRegressionScheduler.class);

    private final EvalGate evalGate;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final String token;
    private final int timeoutSeconds;
    private final HttpClient httpClient;

    public EvalRegressionScheduler(
            EvalGate evalGate,
            ObjectMapper objectMapper,
            @Value("${assistant.knowledge.base-url:}") String baseUrl,
            @Value("${assistant.knowledge.token:}") String token,
            @Value("${assistant.knowledge.timeout-seconds:5}") int timeoutSeconds) {
        this.evalGate = evalGate;
        this.objectMapper = objectMapper;
        this.baseUrl = normalize(baseUrl);
        this.token = token == null ? "" : token;
        this.timeoutSeconds = timeoutSeconds <= 0 ? 5 : timeoutSeconds;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(this.timeoutSeconds, 3)))
                .build();
    }

    @Scheduled(cron = "${assistant.eval.gate.cron}")
    public EvalGate.GateResult runRegression() {
        if (baseUrl.isEmpty()) {
            log.debug("eval regression skipped: assistant.knowledge.base-url 未配置");
            return new EvalGate.GateResult(EvalGate.GateVerdict.REPORT_ONLY, List.of(),
                    "assistant.knowledge.base-url 未配置");
        }
        try {
            String latestRunId = fetchLatestRunId();
            if (latestRunId == null) {
                log.info("eval gate: wiki-Agent 无 RAGAS 运行记录，REPORT_ONLY（不伪造分数）");
                return new EvalGate.GateResult(EvalGate.GateVerdict.REPORT_ONLY, List.of(),
                        "wiki-Agent 无 RAGAS 运行记录");
            }
            EvalRun evalRun = fetchRun(latestRunId);
            EvalGate.GateResult result = evalGate.evaluate(evalRun);
            log.info("eval gate runId={} status={} samples={} verdict={} breaches={} reason={}",
                    latestRunId, evalRun.status(), evalRun.sampleCount(),
                    result.verdict(), result.breaches(), result.reason());
            return result;
        } catch (Exception ex) {
            log.warn("eval regression failed: {}", ex.toString());
            return new EvalGate.GateResult(EvalGate.GateVerdict.REPORT_ONLY, List.of(),
                    "评测取数失败: " + ex.getClass().getSimpleName());
        }
    }

    private String fetchLatestRunId() throws Exception {
        JsonNode runs = readJson(baseUrl + "/api/metrics/ragas/runs");
        if (runs == null || !runs.isArray() || runs.isEmpty()) {
            return null;
        }
        JsonNode first = runs.get(0);
        String id = text(first, "runId");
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
            log.warn("eval fetch {} returned {}", url, response.statusCode());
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
