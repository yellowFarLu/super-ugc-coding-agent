package com.dimension.codeassistant.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import com.dimension.codeassistant.agent.model.AgentAction;
import com.dimension.codeassistant.agent.model.AgentModelRequest;
import com.dimension.codeassistant.agent.model.AgentModelResponse;
import com.dimension.codeassistant.agent.tool.ToolSchema;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OpenAiCompatibleModelClientTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final ConcurrentLinkedQueue<RecordedRequest> REQUESTS = new ConcurrentLinkedQueue<>();

    private static HttpServer server;

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", OpenAiCompatibleModelClientTest::handle);
        server.start();
    }

    @AfterAll
    static void stopServer() {
        server.stop(0);
    }

    @BeforeEach
    void clearRequests() {
        REQUESTS.clear();
    }

    @Test
    void complete_actions_sends_control_and_gateway_schemas_and_preserves_usage() throws Exception {
        JsonNode knowledgeParameters = OBJECT_MAPPER.readTree("""
                {"type":"object","properties":{"query":{"type":"string"},"version":{"type":"string"}},
                "required":["query","version"],"additionalProperties":false}
                """);
        JsonNode patchParameters = OBJECT_MAPPER.readTree("""
                {"type":"object","properties":{"patch":{"type":"string"}},
                "required":["patch"],"additionalProperties":false}
                """);

        AgentModelResponse response = client().completeActions(new AgentModelRequest(
                "action request", null,
                List.of(new ToolSchema("knowledge_search", "业务知识检索", knowledgeParameters),
                        new ToolSchema("apply_patch", "应用补丁", patchParameters))));

        assertThat(REQUESTS).singleElement().satisfies(recorded -> {
            JsonNode request = recorded.body();
            assertThat(request.path("stream").asBoolean()).isFalse();
            assertThat(request.path("tool_choice").asText()).isEqualTo("auto");
            assertThat(request.has("stream_options")).isFalse();
            assertThat(request.path("tools")).extracting(tool -> tool.path("function").path("name").asText())
                    .containsExactly("ask_user", "knowledge_search", "present_product_document",
                            "apply_patch");
            assertThat(request.path("tools")).allSatisfy(tool ->
                    assertThat(tool.path("type").asText()).isEqualTo("function"));
            JsonNode knowledgeTool = findTool(request, "knowledge_search");
            assertThat(knowledgeTool.path("function").path("description").asText()).isEqualTo("业务知识检索");
            assertThat(knowledgeTool.path("function").path("parameters")).isEqualTo(knowledgeParameters);
            assertThat(findTool(request, "apply_patch").path("function").path("parameters"))
                    .isEqualTo(patchParameters);
        });
        assertThat(response.actions()).extracting(AgentAction::type, AgentAction::toolName)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(AgentAction.Type.KNOWLEDGE_SEARCH, "knowledge_search"),
                        org.assertj.core.groups.Tuple.tuple(AgentAction.Type.KNOWLEDGE_SEARCH, "knowledge_search"),
                        org.assertj.core.groups.Tuple.tuple(AgentAction.Type.TOOL_CALL, "apply_patch"));
        assertThat(response.actions().get(2).arguments().path("patch").asText()).isEqualTo("*** Begin Patch");
        assertThat(response.usage().inputTokens()).isEqualTo(11);
        assertThat(response.usage().outputTokens()).isEqualTo(7);
        assertThat(response.usage().totalTokens()).isEqualTo(18);
        assertThat(response.usage().estimatedCostYuan()).isEqualByComparingTo("0.000025");
    }

    @Test
    void plain_text_completion_is_final_response() {
        AtomicReference<String> receivedPrompt = new AtomicReference<>();
        ModelClient.Usage usage = new ModelClient.Usage(2L, 3L, 5L, new BigDecimal("0.000005"));
        ModelClient customClient = new ModelClient() {
            @Override
            public Completion complete(String prompt) {
                receivedPrompt.set(prompt);
                return new Completion("普通文本回答", usage);
            }
        };

        AgentModelResponse response = customClient.completeActions(
                new AgentModelRequest("普通问题", null, List.of()));

        assertThat(receivedPrompt).hasValue("普通问题");
        assertThat(response.usage()).isSameAs(usage);
        assertThat(response.actions()).singleElement().satisfies(action -> {
            assertThat(action.type()).isEqualTo(AgentAction.Type.FINAL_RESPONSE);
            assertThat(action.toolName()).isNull();
            assertThat(action.arguments()).isNull();
            assertThat(action.content()).isEqualTo("普通文本回答");
        });
    }

    @Test
    void openai_plain_text_action_response_is_final_response() {
        AgentModelResponse response = client().completeActions(
                new AgentModelRequest("plain action", null, List.of()));

        assertThat(response.actions()).singleElement().satisfies(action -> {
            assertThat(action.type()).isEqualTo(AgentAction.Type.FINAL_RESPONSE);
            assertThat(action.toolName()).isNull();
            assertThat(action.arguments()).isNull();
            assertThat(action.content()).isEqualTo("普通回答");
        });
        assertThat(response.usage().totalTokens()).isEqualTo(5);
    }

    @Test
    void legacy_text_vision_and_stream_requests_do_not_gain_tool_fields() {
        ModelClient.Completion text = client().complete("legacy text");
        ModelClient.Completion vision = client().complete("inspect image", "data:image/png;base64,abc");
        List<String> deltas = new ArrayList<>();
        ModelClient.Completion stream = client().completeStream("legacy stream", null, delta -> {
            deltas.add(delta);
            return true;
        });

        assertThat(text.content()).isEqualTo("旧文本回答");
        assertThat(vision.content()).isEqualTo("旧文本回答");
        assertThat(stream.content()).isEqualTo("流式");
        assertThat(deltas).containsExactly("流", "式");
        assertThat(stream.usage().totalTokens()).isEqualTo(8);
        assertThat(REQUESTS).hasSize(3);

        JsonNode textRequest = REQUESTS.toArray(RecordedRequest[]::new)[0].body();
        assertThat(textRequest.path("model").asText()).isEqualTo("text-model");
        assertThat(textRequest.path("stream").asBoolean()).isFalse();
        assertThat(textRequest.path("messages").path(0).path("content").asText()).isEqualTo("legacy text");
        assertNoToolFields(textRequest);
        assertThat(textRequest.has("stream_options")).isFalse();

        JsonNode visionRequest = REQUESTS.toArray(RecordedRequest[]::new)[1].body();
        assertThat(visionRequest.path("model").asText()).isEqualTo("vision-model");
        assertThat(visionRequest.path("messages").path(0).path("content").path(0).path("text").asText())
                .isEqualTo("inspect image");
        assertThat(visionRequest.path("messages").path(0).path("content").path(1)
                .path("image_url").path("url").asText()).isEqualTo("data:image/png;base64,abc");
        assertNoToolFields(visionRequest);

        RecordedRequest streamRequest = REQUESTS.toArray(RecordedRequest[]::new)[2];
        assertThat(streamRequest.body().path("stream").asBoolean()).isTrue();
        assertThat(streamRequest.body().path("stream_options").path("include_usage").asBoolean()).isTrue();
        assertThat(streamRequest.accept()).isEqualTo("text/event-stream");
        assertNoToolFields(streamRequest.body());
    }

    private static OpenAiCompatibleModelClient client() {
        return new OpenAiCompatibleModelClient(OBJECT_MAPPER,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "text-model", "vision-model", "test-key", 5,
                new BigDecimal("1"), new BigDecimal("2"), new BigDecimal("3"), new BigDecimal("4"));
    }

    private static JsonNode findTool(JsonNode request, String name) {
        for (JsonNode tool : request.path("tools")) {
            if (name.equals(tool.path("function").path("name").asText())) {
                return tool;
            }
        }
        throw new AssertionError("Missing tool " + name);
    }

    private static void assertNoToolFields(JsonNode request) {
        assertThat(request.has("tools")).isFalse();
        assertThat(request.has("tool_choice")).isFalse();
    }

    private static void handle(HttpExchange exchange) throws IOException {
        String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        JsonNode request;
        try {
            request = OBJECT_MAPPER.readTree(requestBody);
        } catch (Exception ex) {
            respond(exchange, 400, "application/json", "{\"error\":\"bad test request\"}");
            return;
        }
        REQUESTS.add(new RecordedRequest(request, exchange.getRequestHeaders().getFirst("Accept")));
        String prompt = request.path("messages").path(0).path("content").isTextual()
                ? request.path("messages").path(0).path("content").asText() : "";
        if (request.has("tools") && "action request".equals(prompt)) {
            respond(exchange, 200, "application/json", """
                    {"choices":[{"message":{"content":null,"tool_calls":[
                      {"id":"call-1","type":"function","function":{"name":"knowledge_search","arguments":"{\\"query\\":\\"注册变量\\",\\"version\\":\\"2.0\\"}"}},
                      {"id":"call-2","type":"function","function":{"name":"knowledge_search","arguments":"{\\"query\\":\\"创建图片\\",\\"version\\":\\"2.0\\"}"}},
                      {"id":"call-3","type":"function","function":{"name":"apply_patch","arguments":"{\\"patch\\":\\"*** Begin Patch\\"}"}}
                    ]}}],"usage":{"prompt_tokens":11,"completion_tokens":7,"total_tokens":18}}
                    """);
        } else if (request.has("tools") && "plain action".equals(prompt)) {
            respond(exchange, 200, "application/json", """
                    {"choices":[{"message":{"content":"普通回答"}}],
                    "usage":{"prompt_tokens":2,"completion_tokens":3,"total_tokens":5}}
                    """);
        } else if (request.path("stream").asBoolean()) {
            respond(exchange, 200, "text/event-stream", """
                    data: {"choices":[{"delta":{"content":"流"}}]}

                    data: {"choices":[{"delta":{"content":"式"}}],"usage":{"prompt_tokens":5,"completion_tokens":3,"total_tokens":8}}

                    data: [DONE]

                    """);
        } else {
            respond(exchange, 200, "application/json",
                    "{\"choices\":[{\"message\":{\"content\":\"旧文本回答\"}}]}");
        }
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

    private record RecordedRequest(JsonNode body, String accept) {
    }
}
