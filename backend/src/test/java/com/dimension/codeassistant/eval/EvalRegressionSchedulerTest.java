package com.dimension.codeassistant.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.dimension.codeassistant.eval.EvalGate.GateResult;
import com.dimension.codeassistant.eval.EvalGate.GateVerdict;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Task 6：EvalRegressionScheduler 取数+门禁集成测试，真实 HttpServer 对端（非 Mock）。
 * 验证从 wiki-Agent RAGAS JSON（camelCase 指标）解析到 {@link EvalRun} 再到
 * {@link EvalGate} 裁决的完整链路，以及空运行/缺指标的诚实降级。
 */
class EvalRegressionSchedulerTest {

    private static final ObjectMapper OM = new ObjectMapper();

    private HttpServer server;
    private int port;
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private String runsResponse = "[]";
    private int runsStatus = 200;
    private String runDetailResponse = "{}";
    private int runDetailStatus = 200;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.createContext("/api/metrics/ragas/runs", this::handle);
        server.start();
        runsResponse = "[]";
        runsStatus = 200;
        runDetailResponse = "{}";
        runDetailStatus = 200;
        lastPath.set(null);
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        lastPath.set(path);
        byte[] body;
        int status;
        if (path.endsWith("/runs")) {
            body = runsResponse.getBytes(StandardCharsets.UTF_8);
            status = runsStatus;
        } else {
            body = runDetailResponse.getBytes(StandardCharsets.UTF_8);
            status = runDetailStatus;
        }
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        } finally {
            ex.close();
        }
    }

    private EvalRegressionScheduler scheduler(Map<String, Double> baseline) {
        return new EvalRegressionScheduler(
                new EvalGate(baseline),
                new RagasRunClient(OM, "http://127.0.0.1:" + port, "", 5));
    }

    private String runDetail(double faithfulness, int sampleCount, boolean withMetrics) {
        String metrics = withMetrics
                ? "\"faithfulness\":" + faithfulness + ",\"answerRelevancy\":0.9,"
                + "\"contextPrecision\":null,\"contextRecall\":null,"
                + "\"factualCorrectness\":null,\"semanticSimilarity\":null"
                : "\"faithfulness\":null,\"answerRelevancy\":null,"
                + "\"contextPrecision\":null,\"contextRecall\":null,"
                + "\"factualCorrectness\":null,\"semanticSimilarity\":null";
        return "{\"run\":{\"runId\":\"r1\",\"status\":\"OK\",\"sampleCount\":"
                + sampleCount + "," + metrics + "}}";
    }

    @Test
    void 低于基线的RAGAS运行判FAIL() {
        runsResponse = "[{\"runId\":\"r1\"}]";
        runDetailResponse = runDetail(0.6, 10, true);

        GateResult result = scheduler(Map.of("faithfulness", 0.8)).runRegression();

        assertThat(result.verdict()).isEqualTo(GateVerdict.FAIL);
        assertThat(result.breaches()).anyMatch(b -> b.contains("faithfulness"));
        assertThat(lastPath.get()).isEqualTo("/api/metrics/ragas/runs/r1");
    }

    @Test
    void 全部达标判PASS() {
        runsResponse = "[{\"runId\":\"r1\"}]";
        runDetailResponse = runDetail(0.9, 10, true);

        GateResult result = scheduler(Map.of("faithfulness", 0.8, "answer_relevancy", 0.7))
                .runRegression();

        assertThat(result.verdict()).isEqualTo(GateVerdict.PASS);
        assertThat(result.breaches()).isEmpty();
    }

    @Test
    void 无运行记录返回REPORT_ONLY() {
        runsResponse = "[]";

        GateResult result = scheduler(Map.of("faithfulness", 0.8)).runRegression();

        assertThat(result.verdict()).isEqualTo(GateVerdict.REPORT_ONLY);
    }

    @Test
    void 有样本但指标全缺失返回REPORT_ONLY不伪造FAIL() {
        runsResponse = "[{\"runId\":\"r1\"}]";
        runDetailResponse = runDetail(0.0, 5, false);

        GateResult result = scheduler(Map.of("faithfulness", 0.8)).runRegression();

        assertThat(result.verdict()).isEqualTo(GateVerdict.REPORT_ONLY);
    }

    @Test
    void 对端非2xx降级为REPORT_ONLY() {
        runsResponse = "[{\"runId\":\"r1\"}]";
        runsStatus = 503;

        GateResult result = scheduler(Map.of("faithfulness", 0.8)).runRegression();

        assertThat(result.verdict()).isEqualTo(GateVerdict.REPORT_ONLY);
    }
}
