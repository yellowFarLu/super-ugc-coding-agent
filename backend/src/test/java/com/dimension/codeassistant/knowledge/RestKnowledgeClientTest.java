package com.dimension.codeassistant.knowledge;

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
 * Task 2：RestKnowledgeClient 单元测试。
 * 使用真实 HttpServer 对端（非 Mock）验证：
 * 1) 版本/域/topK 参数透传到 REST 请求体；
 * 2) REST 读超时 → 返回降级结果 confidence=DEGRADED；
 * 3) 端点不可达 → 降级。
 */
class RestKnowledgeClientTest {

    private static final ObjectMapper OM = new ObjectMapper();

    private HttpServer server;
    private int port;
    private final AtomicReference<String> receivedBody = new AtomicReference<>();
    private String cannedResponse;
    private long sleepMs;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.createContext("/knowledge/retrieve", this::handle);
        server.start();
        cannedResponse = null;
        sleepMs = 0L;
        receivedBody.set(null);
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            if (sleepMs > 0) {
                Thread.sleep(sleepMs);
            }
            receivedBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = cannedResponse == null ? "{}".getBytes(StandardCharsets.UTF_8)
                    : cannedResponse.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            ex.close();
        }
    }

    private RestKnowledgeClient client(int timeoutSeconds) {
        return new RestKnowledgeClient(OM, "http://127.0.0.1:" + port,
                "test-token", timeoutSeconds, 4000);
    }

    @Test
    void 版本与域与topK透传到请求体() throws Exception {
        cannedResponse = "{\"chunks\":[\"ctx\"],\"sources\":[{\"index\":0,\"docId\":\"d1\","
                + "\"versionNo\":2,\"pageNo\":1,\"snippet\":\"snippet\",\"artifactId\":\"a1\","
                + "\"score\":0.9,\"filename\":\"f.md\"}],\"conflict\":false,\"confidence\":\"HIGH\"}";

        KnowledgeResult result = client(5).search(
                new KnowledgeQuery("如何注册变量", "2.0", "dimension", 3));

        assertThat(receivedBody.get()).contains("\"query\":\"如何注册变量\"");
        assertThat(receivedBody.get()).contains("\"version\":\"2.0\"");
        assertThat(receivedBody.get()).contains("\"domain\":\"dimension\"");
        assertThat(receivedBody.get()).contains("\"topK\":3");
        assertThat(result.confidence()).isEqualTo("HIGH");
        assertThat(result.sources()).hasSize(1);
        assertThat(result.sources().get(0).docId()).isEqualTo("d1");
        assertThat(result.sources().get(0).versionNo()).isEqualTo(2);
    }

    @Test
    void 读超时返回降级结果() {
        sleepMs = 2500L;
        cannedResponse = "{\"sources\":[]}";

        KnowledgeResult result = client(1).search(new KnowledgeQuery("q", "2.0", null, null));

        assertThat(result.confidence()).isEqualTo("DEGRADED");
        assertThat(result.sources()).isEmpty();
    }

    @Test
    void 端点不可达返回降级结果() {
        RestKnowledgeClient unreachable = new RestKnowledgeClient(OM,
                "http://127.0.0.1:1", "t", 1, 1000);

        KnowledgeResult result = unreachable.search(new KnowledgeQuery("q", "2.0", null, null));

        assertThat(result.confidence()).isEqualTo("DEGRADED");
    }
}
