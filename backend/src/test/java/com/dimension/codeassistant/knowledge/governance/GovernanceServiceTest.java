package com.dimension.codeassistant.knowledge.governance;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Task 5：GovernanceService 单元测试。
 * 使用真实 HttpServer 对端（非 Mock）镜像 wiki-Agent 的 JSON 契约，验证：
 * 1) 冲突列表映射：每条带 recommendedResolution=KEEP_BOTH + annotation=CONFLICT，字段保留；
 * 2) 过期知识按 staleScore 降序排列；
 * 3) 请求透传 status=DETECTED 与 refresh=true 查询参数；
 * 4) 非 2xx / 不可达 → 降级（空列表 + degraded=true），不抛错阻断 Agent。
 */
class GovernanceServiceTest {

    private static final ObjectMapper OM = new ObjectMapper();

    private HttpServer server;
    private int port;
    private final AtomicReference<String> requestUri = new AtomicReference<>();
    private String conflictsResponse;
    private int conflictsStatus = 200;
    private String aggregationResponse;
    private int aggregationStatus = 200;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.createContext("/api/conflicts", this::handleConflicts);
        server.createContext("/api/metrics/aggregation", this::handleAggregation);
        server.start();
        conflictsResponse = null;
        conflictsStatus = 200;
        aggregationResponse = null;
        aggregationStatus = 200;
        requestUri.set(null);
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void handleConflicts(HttpExchange ex) throws IOException {
        requestUri.set(ex.getRequestURI().toString());
        byte[] body = (conflictsResponse == null ? "[]" : conflictsResponse)
                .getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(conflictsStatus, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        } finally {
            ex.close();
        }
    }

    private void handleAggregation(HttpExchange ex) throws IOException {
        requestUri.set(ex.getRequestURI().toString());
        byte[] body = (aggregationResponse == null ? "{}" : aggregationResponse)
                .getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(aggregationStatus, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        } finally {
            ex.close();
        }
    }

    private GovernanceService service() {
        return new GovernanceService(OM, "http://127.0.0.1:" + port, "test-token", 5);
    }

    @Test
    void 冲突列表映射KEEP_BOTH与冲突注解并保留字段() {
        conflictsResponse = "["
                + "{\"id\":1,\"chunkIdA\":\"c-a\",\"chunkIdB\":\"c-b\",\"similarity\":0.95,"
                + "\"domainTag\":\"industry\",\"subDomainTag\":\"dsp\",\"status\":\"DETECTED\","
                + "\"resolution\":null,\"resolutionHint\":\"KEEP_BOTH\",\"source\":\"SCAN\","
                + "\"detectedAt\":\"2026-01-01T00:00:00Z\"},"
                + "{\"id\":2,\"chunkIdA\":\"c-x\",\"chunkIdB\":\"c-y\",\"similarity\":0.8,"
                + "\"status\":\"DETECTED\",\"resolutionHint\":null,\"source\":\"INGEST\","
                + "\"detectedAt\":\"2026-01-02T00:00:00Z\"}"
                + "]";

        GovernanceItems<ConflictItem> result = service().conflicts();

        assertThat(result.degraded()).isFalse();
        assertThat(result.items()).hasSize(2);
        ConflictItem first = result.items().get(0);
        assertThat(first.id()).isEqualTo(1L);
        assertThat(first.chunkIdA()).isEqualTo("c-a");
        assertThat(first.chunkIdB()).isEqualTo("c-b");
        assertThat(first.similarity()).isEqualTo(0.95);
        assertThat(first.domainTag()).isEqualTo("industry");
        assertThat(first.recommendedResolution()).isEqualTo("KEEP_BOTH");
        assertThat(first.annotation()).isEqualTo("CONFLICT");
        assertThat(result.items().get(1).recommendedResolution()).isEqualTo("KEEP_BOTH");
        assertThat(requestUri.get()).contains("status=DETECTED");
    }

    @Test
    void 过期知识按staleScore降序排列() {
        aggregationResponse = "{\"aggregatedAt\":\"2026-01-01T00:00:00Z\",\"staleKnowledge\":["
                + "{\"chunkId\":\"s1\",\"docId\":\"d1\",\"domainTag\":\"industry\",\"subDomainTag\":\"dsp\","
                + "\"createdBy\":\"alice\",\"createdAt\":\"2025-01-01T00:00:00Z\","
                + "\"recentRetrievals\":0,\"staleScore\":0.1},"
                + "{\"chunkId\":\"s2\",\"docId\":\"d2\",\"domainTag\":\"industry\",\"subDomainTag\":\"dsp\","
                + "\"createdBy\":\"bob\",\"createdAt\":\"2024-01-01T00:00:00Z\","
                + "\"recentRetrievals\":1,\"staleScore\":0.25},"
                + "{\"chunkId\":\"s3\",\"docId\":\"d3\",\"createdBy\":\"carol\","
                + "\"createdAt\":\"2023-01-01T00:00:00Z\",\"recentRetrievals\":0,\"staleScore\":0.05}"
                + "]}";

        GovernanceItems<StaleItem> result = service().stale();

        assertThat(result.degraded()).isFalse();
        assertThat(result.items()).extracting(StaleItem::chunkId)
                .containsExactly("s2", "s1", "s3");
        assertThat(result.items()).extracting(StaleItem::staleScore)
                .containsExactly(0.25, 0.1, 0.05);
        assertThat(requestUri.get()).contains("refresh=true");
    }

    @Test
    void 非2xx返回降级不抛错() {
        conflictsStatus = 500;
        conflictsResponse = "{\"error\":\"boom\"}";

        GovernanceItems<ConflictItem> result = service().conflicts();

        assertThat(result.degraded()).isTrue();
        assertThat(result.items()).isEmpty();
    }

    @Test
    void 不可达返回降级() {
        GovernanceService unreachable =
                new GovernanceService(OM, "http://127.0.0.1:1", "test-token", 2);

        GovernanceItems<StaleItem> result = unreachable.stale();

        assertThat(result.degraded()).isTrue();
        assertThat(result.items()).isEmpty();
    }

    @Test
    void 空baseUrl直接降级不发请求() {
        GovernanceService empty = new GovernanceService(OM, "", "t", 2);

        assertThat(empty.conflicts().degraded()).isTrue();
        assertThat(empty.stale().degraded()).isTrue();
    }
}
