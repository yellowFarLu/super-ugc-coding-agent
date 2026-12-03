package com.dimension.codeassistant.memory.history;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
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

class OpenAiCompatibleEmbeddingClientTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private HttpServer server;
    private String baseUrl;
    private int responseStatus;
    private String responseBody;
    private final AtomicReference<String> requestPath = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<JsonNode> requestBody = new AtomicReference<>();

    @BeforeEach
    void startHttpPeer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/embeddings", this::handle);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        responseStatus = 200;
        responseBody = "{\"data\":[{\"embedding\":[0.25,-0.5,1.0]}]}";
    }

    @AfterEach
    void stopHttpPeer() {
        server.stop(0);
    }

    @Test
    void posts_model_and_input_to_embeddings_and_returns_vector() {
        float[] vector = client().embed("仅提炼后的历史经验");

        assertThat(requestPath.get()).isEqualTo("/embeddings");
        assertThat(authorization.get()).isEqualTo("Bearer test-key");
        assertThat(requestBody.get().path("model").asText()).isEqualTo("history-embedding");
        assertThat(requestBody.get().path("input").asText()).isEqualTo("仅提炼后的历史经验");
        assertThat(vector).containsExactly(0.25f, -0.5f, 1.0f);
    }

    @Test
    void non_success_response_degrades_to_empty_vector() {
        responseStatus = 503;
        responseBody = "{\"error\":\"unavailable\"}";

        assertThat(client().embed("history")).isEmpty();
    }

    @Test
    void missing_or_empty_embedding_degrades_to_empty_vector() {
        responseBody = "{\"data\":[{\"embedding\":[]}]}";

        assertThat(client().embed("history")).isEmpty();

        responseBody = "{\"data\":[]}";
        assertThat(client().embed("history")).isEmpty();
    }

    private OpenAiCompatibleEmbeddingClient client() {
        return new OpenAiCompatibleEmbeddingClient(
                OBJECT_MAPPER, baseUrl, "test-key", "history-embedding", 2);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            requestPath.set(exchange.getRequestURI().getPath());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestBody.set(OBJECT_MAPPER.readTree(exchange.getRequestBody()));
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        } finally {
            exchange.close();
        }
    }
}
