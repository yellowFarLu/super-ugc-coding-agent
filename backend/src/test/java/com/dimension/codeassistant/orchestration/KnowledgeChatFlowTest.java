package com.dimension.codeassistant.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import com.dimension.codeassistant.observability.AsyncEventWriter;
import com.dimension.codeassistant.observability.EventRepository;
import com.dimension.codeassistant.observability.TraceEvent;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 真实 Spring + MySQL + 本地 wiki/模型 HTTP 对端，验证知识检索进入同步与流式主链路。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password=",
        "assistant.model.api-key=test-key"
})
class KnowledgeChatFlowTest {

    private static final String RUN_ID = UUID.randomUUID().toString().replace("-", "");
    private static final HttpServer WIKI = startServer();
    private static final HttpServer MODEL = startServer();
    private static final ConcurrentLinkedQueue<String> WIKI_REQUESTS = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<String> MODEL_REQUESTS = new ConcurrentLinkedQueue<>();

    static {
        WIKI.createContext("/knowledge/retrieve", exchange -> {
            WIKI_REQUESTS.add(read(exchange));
            respond(exchange, 200, "application/json", """
                    {"chunks":["ac.createImage 用于创建图片。"],
                    "sources":[{"index":0,"docId":"doc-image","versionNo":2,"pageNo":1,
                    "snippet":"ac.createImage 用于创建图片。","artifactId":"a1","score":0.9,
                    "filename":"image-api.md"}],"conflict":false,"confidence":"HIGH"}
                    """);
        });
        MODEL.createContext("/v1/chat/completions", exchange -> {
            String request = read(exchange);
            MODEL_REQUESTS.add(request);
            if (request.contains("【检索到的知识】")) {
                respond(exchange, 200, "application/json",
                        "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"已根据知识文档回答。\"}}]}");
            } else {
                respond(exchange, 200, "application/json",
                        "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"tool_calls\":[{\"id\":\"call-1\","
                                + "\"type\":\"function\",\"function\":{\"name\":\"knowledge_search\","
                                + "\"arguments\":\"" + knowledgeArguments(request) + "\"}}]}}]}");
            }
        });
        WIKI.start();
        MODEL.start();
    }

    @DynamicPropertySource
    static void localServices(DynamicPropertyRegistry registry) {
        registry.add("assistant.knowledge.base-url",
                () -> "http://127.0.0.1:" + WIKI.getAddress().getPort());
        registry.add("assistant.model.base-url",
                () -> "http://127.0.0.1:" + MODEL.getAddress().getPort() + "/v1");
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private AsyncEventWriter writer;

    @Autowired
    private EventRepository repository;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        WIKI_REQUESTS.clear();
        MODEL_REQUESTS.clear();
    }

    @AfterAll
    static void stopServers() {
        WIKI.stop(0);
        MODEL.stop(0);
    }

    @Test
    void knowledge_question_retrieves_wiki_and_injects_context_before_model() {
        ResponseEntity<Map> response = restTemplate.postForEntity("/api/chat", request(
                "trace-knowledge-sync", RUN_ID + "-knowledge", "你的知识库有哪些知识"), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(WIKI_REQUESTS).singleElement().satisfies(body -> assertThat(body)
                .contains("\"version\":\"2.0\"", "\"topK\":5", "\"query\":\"你的知识库有哪些知识\""));
        assertThat(MODEL_REQUESTS).anySatisfy(body -> assertThat(body)
                .contains("【检索到的知识】", "ac.createImage 用于创建图片。", "image-api.md"));
        writer.flush(Duration.ofSeconds(5));
        assertThat(repository.findByTraceId("trace-knowledge-sync")).extracting(TraceEvent::stage)
                .containsExactly("ASK", "SCOPE_GUARD", "KNOWLEDGE_SEARCH", "MODEL_OUTPUT");
    }

    @Test
    void platform_api_how_to_question_also_retrieves_knowledge() {
        ResponseEntity<Map> response = restTemplate.postForEntity("/api/chat", request(
                "trace-knowledge-api", RUN_ID + "-knowledge-api", "如何注册变量"), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(WIKI_REQUESTS).singleElement().satisfies(body -> assertThat(body)
                .contains("\"query\":\"如何注册变量\"", "\"version\":\"2.0\"", "\"topK\":5"));
    }

    @Test
    void stream_emits_searching_then_document_count_before_answer() {
        ResponseEntity<String> response = restTemplate.postForEntity("/api/chat/stream", request(
                "trace-knowledge-stream", RUN_ID + "-knowledge-stream", "你的知识库有哪些知识"), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        String body = response.getBody();
        assertThat(body).contains("event:knowledge");
        assertThat(body).contains("\"status\":\"searching\"");
        assertThat(body).contains("\"status\":\"completed\"", "\"count\":1");
        assertThat(body.indexOf("\"status\":\"searching\""))
                .isLessThan(body.indexOf("\"status\":\"completed\""));
        assertThat(body.indexOf("\"status\":\"completed\"")).isLessThan(body.indexOf("event:delta"));
    }

    private static String knowledgeArguments(String request) {
        int current = request.indexOf("【当前用户输入】");
        int end = current < 0 ? -1 : request.indexOf("</current_input>", current);
        String input = current >= 0 ? request.substring(current, end < 0 ? request.length() : end) : request;
        String query = input.contains("如何注册变量") ? "如何注册变量" : "你的知识库有哪些知识";
        return "{\\\"query\\\":\\\"" + query + "\\\",\\\"version\\\":\\\"2.0\\\",\\\"topK\\\":5}";
    }

    private static HttpEntity<Map<String, String>> request(String traceId, String sessionId, String message) {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Trace-Id", traceId);
        headers.add("X-Session-Id", sessionId);
        return new HttpEntity<>(Map.of("sessionId", sessionId, "message", message), headers);
    }

    private static HttpServer startServer() {
        try {
            return HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private static String read(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        } finally {
            exchange.close();
        }
    }
}
