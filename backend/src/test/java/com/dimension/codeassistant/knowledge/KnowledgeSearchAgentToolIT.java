package com.dimension.codeassistant.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import com.dimension.codeassistant.agent.tool.ToolCommand;
import com.dimension.codeassistant.agent.tool.ToolExecutionContext;
import com.dimension.codeassistant.agent.tool.ToolResult;
import com.dimension.codeassistant.tool.ToolPolicy;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class KnowledgeSearchAgentToolIT {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private HttpServer server;
    private int port;
    private final AtomicReference<String> receivedBody = new AtomicReference<>();
    private final AtomicReference<String> cannedResponse = new AtomicReference<>();
    private final AtomicInteger statusCode = new AtomicInteger();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.createContext("/knowledge/retrieve", this::handle);
        server.start();
        receivedBody.set(null);
        cannedResponse.set("{}");
        statusCode.set(200);
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void delegates_all_arguments_and_preserves_filtered_reranked_sources() {
        cannedResponse.set("{\"sources\":["
                + source(0, "semantic", 2, "其他说明")
                + "," + source(1, "old", 1, "registerVariable 旧版")
                + "," + source(2, "exact", 2, "registerVariable 用于注册变量")
                + "],\"chunks\":[\"chunk context\"],\"conflict\":false,\"confidence\":\"HIGH\"}");

        ToolResult result = tool().execute(new ToolCommand("task-1", "step-1", arguments()),
                new ToolExecutionContext("user-1", "session-1", null, false));

        assertThat(receivedBody.get()).contains("\"query\":\"registerVariable\"");
        assertThat(receivedBody.get()).contains("\"version\":\"2.0\"");
        assertThat(receivedBody.get()).contains("\"domain\":\"dimension\"");
        assertThat(receivedBody.get()).contains("\"topK\":3");
        assertThat(result.status()).isEqualTo(ToolResult.Status.OK);
        assertThat(result.content()).isEqualTo("chunk context");
        assertThat(result.structuredData().path("confidence").asText()).isEqualTo("HIGH");
        assertThat(result.structuredData().path("sources")).hasSize(2);
        assertThat(result.structuredData().path("sources").get(0).path("docId").asText()).isEqualTo("exact");
        assertThat(result.structuredData().path("sources").get(1).path("docId").asText()).isEqualTo("semantic");
    }

    @Test
    void empty_result_preserves_low_status_and_empty_sources() {
        cannedResponse.set("{\"sources\":[],\"chunks\":[],\"conflict\":false,\"confidence\":\"LOW\"}");

        ToolResult result = tool().execute(new ToolCommand("task-1", "step-1", arguments()),
                new ToolExecutionContext("user-1", "session-1", null, false));

        assertThat(result.status()).isEqualTo(ToolResult.Status.OK);
        assertThat(result.errorCode()).isNull();
        assertThat(result.content()).isEmpty();
        assertThat(result.structuredData().path("confidence").asText()).isEqualTo("LOW");
        assertThat(result.structuredData().path("sources")).isEmpty();
    }

    @Test
    void wiki_non_2xx_preserves_degraded_status_and_sources() {
        statusCode.set(503);
        cannedResponse.set("{\"sources\":[" + source(0, "ignored", 2, "ignored")
                + "],\"chunks\":[\"ignored\"],\"confidence\":\"HIGH\"}");

        ToolResult result = tool().execute(new ToolCommand("task-1", "step-1", arguments()),
                new ToolExecutionContext("user-1", "session-1", null, false));

        assertThat(result.status()).isEqualTo(ToolResult.Status.FAILED);
        assertThat(result.errorCode()).isEqualTo("KNOWLEDGE_DEGRADED");
        assertThat(result.structuredData().path("confidence").asText()).isEqualTo("DEGRADED");
        assertThat(result.structuredData().path("sources")).isEmpty();
        assertThat(result.content()).isEmpty();
    }

    private KnowledgeSearchAgentTool tool() {
        RestKnowledgeClient client = new RestKnowledgeClient(OBJECT_MAPPER,
                "http://127.0.0.1:" + port, "test-token", 5, 4000);
        KnowledgeToolProvider provider = new KnowledgeToolProvider(client, new ToolRegistry(new ToolPolicy()));
        return new KnowledgeSearchAgentTool(provider, OBJECT_MAPPER);
    }

    private JsonNode arguments() {
        return OBJECT_MAPPER.createObjectNode()
                .put("query", "registerVariable")
                .put("version", "2.0")
                .put("domain", "dimension")
                .put("topK", 3);
    }

    private static String source(int index, String docId, int version, String snippet) {
        return "{\"index\":" + index + ",\"docId\":\"" + docId + "\",\"versionNo\":" + version
                + ",\"pageNo\":1,\"snippet\":\"" + snippet + "\",\"artifactId\":\"artifact-" + docId
                + "\",\"score\":0.9,\"filename\":\"" + docId + ".md\"}";
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = cannedResponse.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(statusCode.get(), body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        } finally {
            exchange.close();
        }
    }
}
