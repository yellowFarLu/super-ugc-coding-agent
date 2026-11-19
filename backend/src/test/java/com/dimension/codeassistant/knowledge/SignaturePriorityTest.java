package com.dimension.codeassistant.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.dimension.codeassistant.tool.ToolPolicy;
import com.dimension.codeassistant.tool.ToolRegistry;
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
 * Task 3：版本必填、版本过滤、api_signature 精确优先。
 * 使用真实 HttpServer 对端返回预制来源，验证适配器的重排/过滤/校验逻辑（非 Mock）。
 */
class SignaturePriorityTest {

    private static final ObjectMapper OM = new ObjectMapper();

    private HttpServer server;
    private int port;
    private final AtomicReference<String> cannedResponse = new AtomicReference<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.createContext("/knowledge/retrieve", this::handle);
        server.start();
        cannedResponse.set(null);
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            ex.getRequestBody().readAllBytes();
            byte[] body = (cannedResponse.get() == null ? "{}" : cannedResponse.get())
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        } finally {
            ex.close();
        }
    }

    private KnowledgeToolProvider provider() {
        RestKnowledgeClient client = new RestKnowledgeClient(OM,
                "http://127.0.0.1:" + port, "token", 5, 4000);
        return new KnowledgeToolProvider(client, new ToolRegistry(new ToolPolicy()));
    }

    private String twoSources() {
        // b 在前但 snippet 不含签名；a 在后但 snippet 含精确签名 registerVariable
        return "{\"sources\":["
                + "{\"index\":1,\"docId\":\"b\",\"versionNo\":2,\"pageNo\":1,\"snippet\":\"无关内容\",\"artifactId\":null,\"score\":0.5,\"filename\":\"b.md\"},"
                + "{\"index\":0,\"docId\":\"a\",\"versionNo\":2,\"pageNo\":2,\"snippet\":\"registerVariable 用于注册变量\",\"artifactId\":\"api-1\",\"score\":0.9,\"filename\":\"a.md\"}"
                + "],\"chunks\":[],\"conflict\":false,\"confidence\":\"HIGH\"}";
    }

    @Test
    void 精确签名命中排在语义结果之前() {
        cannedResponse.set(twoSources());

        KnowledgeResult result = provider().search(
                new KnowledgeQuery("registerVariable", "2.0", null, null));

        assertThat(result.sources()).hasSize(2);
        assertThat(result.sources().get(0).docId()).isEqualTo("a");
        assertThat(result.sources().get(1).docId()).isEqualTo("b");
    }

    @Test
    void 版本过滤只保留匹配版本() {
        // 返回 1.0 与 2.0 两个来源，请求 2.0 应只剩 2.0
        cannedResponse.set("{\"sources\":["
                + "{\"index\":0,\"docId\":\"old\",\"versionNo\":1,\"snippet\":\"旧版\",\"score\":0.9,\"filename\":\"old.md\"},"
                + "{\"index\":1,\"docId\":\"new\",\"versionNo\":2,\"snippet\":\"新版 registerVariable\",\"score\":0.8,\"filename\":\"new.md\"}"
                + "],\"conflict\":false,\"confidence\":\"HIGH\"}");

        KnowledgeResult result = provider().search(
                new KnowledgeQuery("registerVariable", "2.0", null, null));

        assertThat(result.sources()).extracting(KnowledgeSource::docId).containsExactly("new");
    }

    @Test
    void 缺版本抛校验异常() {
        KnowledgeToolProvider p = provider();
        assertThrows(KnowledgeValidationException.class,
                () -> p.search(new KnowledgeQuery("x", null, null, null)));
        assertThrows(KnowledgeValidationException.class,
                () -> p.search(new KnowledgeQuery("x", "  ", null, null)));
    }
}
