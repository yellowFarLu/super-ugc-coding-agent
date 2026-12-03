package com.dimension.codeassistant.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import com.dimension.codeassistant.agent.task.AgentTask;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.agent.task.WaitReason;
import com.dimension.codeassistant.taskplan.TaskEvent;
import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.model.CursorContext;
import com.dimension.codeassistant.context.model.InsertResult;
import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.RegisterResult;
import com.dimension.codeassistant.context.model.Selection;
import com.dimension.codeassistant.context.model.UiRegistration;
import com.dimension.codeassistant.context.model.VariableSpec;
import com.dimension.codeassistant.gateway.SseSender;
import com.dimension.codeassistant.observability.AsyncEventWriter;
import com.dimension.codeassistant.observability.EventRepository;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.observability.TraceEvent;
import com.dimension.codeassistant.session.MessageRepository;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionRepository;
import com.dimension.codeassistant.session.SessionService;
import com.dimension.codeassistant.taskplan.TaskState;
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
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 旧 /api/chat 与 /api/chat/stream 的兼容投影测试：真实 MySQL、真实 Redis、真实 wiki/模型 HTTP 对端。
 * 断言旧字段、旧事件顺序、单一会话消息、单次记忆提炼与断连不落半截。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password=",
        "assistant.model.api-key=test-key"
})
class AgentChatCompatibilityIT {

    private static final String RUN_ID = UUID.randomUUID().toString().replace("-", "");
    private static final String SELECTED_CODE =
            "const resource = \"ui.png\";\nawait ac.createImage({ resId: resource });";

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
            String current = currentInput(request);
            if (current.contains("模型不可用")) {
                respond(exchange, 500, "text/plain", "model down");
                return;
            }
            if (request.contains("【历史追问】")) {
                if (request.contains("【检索到的知识】")) {
                    respond(exchange, 200, "application/json", toolCall("present_product_document",
                            presentDocumentArguments()));
                } else {
                    respond(exchange, 200, "application/json", toolCall("knowledge_search",
                            "{\\\"query\\\":\\\"角色面板如何注册\\\",\\\"version\\\":\\\"2.0\\\",\\\"topK\\\":5}"));
                }
                return;
            }
            if (current.contains("帮我改一下")) {
                respond(exchange, 200, "application/json", toolCall("ask_user",
                        "{\\\"question\\\":\\\"目标平台版本是什么？\\\"}"));
                return;
            }
            if (current.contains("知识库")) {
                if (request.contains("【检索到的知识】")) {
                    respond(exchange, 200, "application/json",
                            content("已根据知识文档回答：ac.createImage 用于创建图片。"));
                } else {
                    respond(exchange, 200, "application/json", toolCall("knowledge_search",
                            "{\\\"query\\\":\\\"你的知识库有哪些知识\\\",\\\"version\\\":\\\"2.0\\\",\\\"topK\\\":5}"));
                }
                return;
            }
            respond(exchange, 200, "application/json",
                    content("这是一段代码：\n```lua\nprint('hello')\n```\n请查收。"));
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
    private AssistantChatService chatService;

    @Autowired
    private SessionService sessionService;

    @Autowired
    private SessionRepository sessionRepository;

    @Autowired
    private MessageRepository messageRepository;

    @Autowired
    private AgentTaskStore taskStore;

    @Autowired
    private EventRepository eventRepository;

    @Autowired
    private AsyncEventWriter eventWriter;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        MODEL_REQUESTS.clear();
        WIKI_REQUESTS.clear();
    }

    @AfterEach
    void clearTrace() {
        TraceContext.clear();
    }

    @AfterAll
    static void stopServers() {
        WIKI.stop(0);
        MODEL.stop(0);
    }

    @Test
    void sync_projection_keeps_legacy_fields_event_order_messages_and_single_memory_job() {
        SessionRecord session = sessionService.create(RUN_ID + "-plain", "兼容同步");
        String message = "请用 2.0 版本写一段示例代码";

        ResponseEntity<Map> response = restTemplate.postForEntity("/api/chat", request(
                RUN_ID + "-trace-plain", session.sessionId(), message), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map body = response.getBody();
        assertThat(body.get("turnId")).isNotNull();
        assertThat((String) body.get("content")).contains("print('hello')");
        List<?> codeBlocks = (List<?>) body.get("codeBlocks");
        assertThat(codeBlocks).hasSize(1);
        assertThat(codeBlocks.get(0)).isEqualTo("print('hello')\n");
        assertThat(body).containsKey("clarify");
        assertThat(body).containsKey("enrichedRequirement");
        assertThat(body.get("enrichedRequirement")).isNull();
        assertThat(body.get("taskId")).isNotNull();

        flush();
        assertThat(eventRepository.findByTraceId(RUN_ID + "-trace-plain"))
                .extracting(TraceEvent::stage)
                .containsExactly("ASK", "SCOPE_GUARD", "MODEL_OUTPUT", "CODE_BLOCK");
        assertThat(eventRepository.findByTraceId(RUN_ID + "-trace-plain"))
                .extracting(TraceEvent::turnId).containsOnly((String) body.get("turnId"));

        List<String> stored = messageRepository.listBySession(session.sessionId()).stream()
                .map(item -> item.role() + ":" + item.content()).toList();
        assertThat(stored).containsExactly("USER:" + message,
                "ASSISTANT:这是一段代码：\n```lua\nprint('hello')\n```\n请查收。");
        assertThat(jobCount(session.sessionId())).isEqualTo(1);
    }

    @Test
    void stream_projection_emits_meta_delta_done_and_code_blocks() {
        SessionRecord session = sessionService.create(RUN_ID + "-stream", "兼容流式");

        ResponseEntity<String> response = restTemplate.postForEntity("/api/chat/stream", request(
                RUN_ID + "-trace-stream", session.sessionId(), "请输出 lua 示例"), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        String body = response.getBody();
        assertThat(body).contains("event:meta", "event:delta", "event:done");
        assertThat(body.indexOf("event:meta")).isLessThan(body.indexOf("event:delta"));
        assertThat(body.indexOf("event:delta")).isLessThan(body.indexOf("event:done"));
        assertThat(body).contains("\"codeBlocks\":[\"print('hello')\\n\"]");
    }

    @Test
    void knowledge_keeps_legacy_trace_and_stream_order() {
        SessionRecord session = sessionService.create(RUN_ID + "-knowledge", "兼容知识");

        ResponseEntity<Map> response = restTemplate.postForEntity("/api/chat", request(
                RUN_ID + "-trace-knowledge", session.sessionId(), "你的知识库有哪些知识"), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat((String) response.getBody().get("content")).contains("ac.createImage");
        assertThat(WIKI_REQUESTS).singleElement().satisfies(body -> assertThat(body)
                .contains("\"version\":\"2.0\"", "\"topK\":5", "\"query\":\"你的知识库有哪些知识\""));
        flush();
        assertThat(eventRepository.findByTraceId(RUN_ID + "-trace-knowledge"))
                .extracting(TraceEvent::stage)
                .containsExactly("ASK", "SCOPE_GUARD", "KNOWLEDGE_SEARCH", "MODEL_OUTPUT");

        SessionRecord streamSession = sessionService.create(RUN_ID + "-knowledge-stream", "兼容知识流式");
        ResponseEntity<String> stream = restTemplate.postForEntity("/api/chat/stream", request(
                RUN_ID + "-trace-knowledge-stream", streamSession.sessionId(), "你的知识库有哪些知识"),
                String.class);
        String body = stream.getBody();
        assertThat(body).contains("event:meta", "event:knowledge", "event:delta", "event:done");
        assertThat(body.indexOf("\"status\":\"searching\""))
                .isLessThan(body.indexOf("\"status\":\"completed\""));
        assertThat(body.indexOf("\"status\":\"completed\"")).isLessThan(body.indexOf("event:delta"));
    }

    @Test
    void out_of_scope_and_model_unavailable_keep_legacy_error_semantics() {
        SessionRecord refusal = sessionService.create(RUN_ID + "-scope", "兼容域外");
        ResponseEntity<Map> refused = restTemplate.postForEntity("/api/chat", request(
                RUN_ID + "-trace-scope", refusal.sessionId(), "今天天气怎么样"), Map.class);
        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat((String) refused.getBody().get("content")).contains("不在我的能力范围内");
        assertThat((List<?>) refused.getBody().get("codeBlocks")).isEmpty();
        flush();
        assertThat(eventRepository.findByTraceId(RUN_ID + "-trace-scope"))
                .extracting(TraceEvent::stage).containsExactly("ASK", "SCOPE_GUARD");
        assertThat(eventRepository.findByTraceId(RUN_ID + "-trace-scope").get(1).result()).isEqualTo("BLOCK");
        assertThat(MODEL_REQUESTS).isEmpty();
        assertThat(jobCount(refusal.sessionId())).isZero();

        SessionRecord unavailable = sessionService.create(RUN_ID + "-model", "兼容模型失败");
        ResponseEntity<Map> failed = restTemplate.postForEntity("/api/chat", request(
                RUN_ID + "-trace-model", unavailable.sessionId(), "模型不可用测试"), Map.class);
        assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(failed.getBody()).containsEntry("error", "MODEL_HTTP_500");
        flush();
        assertThat(eventRepository.findByTraceId(RUN_ID + "-trace-model"))
                .extracting(TraceEvent::stage).containsExactly("ASK", "SCOPE_GUARD", "MODEL_OUTPUT");
        assertThat(eventRepository.findByTraceId(RUN_ID + "-trace-model").get(2).result()).isEqualTo("ERROR");
        assertThat(taskStore.findActive(unavailable.sessionId()).orElseThrow().state())
                .isEqualTo(TaskState.SUSPENDED);

        SessionRecord streamSession = sessionService.create(RUN_ID + "-model-stream", "兼容模型失败流式");
        String stream = restTemplate.postForEntity("/api/chat/stream", request(
                RUN_ID + "-trace-model-stream", streamSession.sessionId(), "模型不可用测试"), String.class).getBody();
        assertThat(stream).contains("event:error").contains("MODEL_HTTP_500").doesNotContain("event:done");
    }

    @Test
    void clarification_answer_and_document_projection_stay_on_one_task_with_real_sources() {
        SessionRecord session = sessionService.create(RUN_ID + "-document", "兼容文档");

        ResponseEntity<Map> clarify = restTemplate.postForEntity("/api/chat", request(
                RUN_ID + "-trace-document-clarify", session.sessionId(), "帮我改一下"), Map.class);
        assertThat(clarify.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat((Map<?, ?>) clarify.getBody().get("clarify")).isNotNull();
        String taskId = (String) clarify.getBody().get("taskId");
        assertThat(taskId).isNotNull();
        assertThat(taskStore.findActive(session.sessionId()).orElseThrow().waitReason())
                .isEqualTo(WaitReason.QUESTION);

        ResponseEntity<Map> document = restTemplate.postForEntity("/api/chat", request(
                RUN_ID + "-trace-document", session.sessionId(), "2.0 修改角色"), Map.class);
        assertThat(document.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map body = document.getBody();
        assertThat(body.get("taskId")).isEqualTo(taskId);
        assertThat(body.get("documentVersion")).isEqualTo(1);
        String markdown = (String) body.get("enrichedRequirement");
        assertThat(markdown).isNotNull().contains("验收标准", "来源");
        assertThat(body.get("content")).isEqualTo(markdown);
        assertThat(taskStore.findActive(session.sessionId()).orElseThrow().taskId()).isEqualTo(taskId);
        assertThat(taskStore.currentView(session.sessionId()).orElseThrow().document().sources())
                .singleElement().satisfies(source -> assertThat(source.docId()).isEqualTo("doc-image"));
    }

    @Test
    void disconnect_before_final_does_not_persist_partial_answer_or_enqueue() {
        SessionRecord session = sessionService.create(RUN_ID + "-disconnect", "兼容断连");
        RecordingSender sender = new RecordingSender();
        TraceContext.bind(RUN_ID + "-trace-disconnect", null);

        chatService.stream(new ChatRequest(session.sessionId(), "请用 2.0 版本写一段示例代码", null, null), sender);

        assertThat(sender.events).containsExactly("meta", "delta");
        List<String> roles = messageRepository.listBySession(session.sessionId()).stream()
                .map(item -> item.role()).toList();
        assertThat(roles).containsExactly("USER");
        assertThat(jobCount(session.sessionId())).isZero();
    }

    @Test
    void suspended_permission_and_running_tasks_return_conflict_without_model_or_tools() {
        assertConflict(TaskState.SUSPENDED, null, "TASK_SUSPENDED");
        assertConflict(TaskState.WAITING_CONFIRM, WaitReason.PERMISSION, "TASK_WAITING_PERMISSION");
        assertConflict(TaskState.RUNNING, null, "TASK_RUNNING");
    }

    @Test
    void suspended_conflict_stream_emits_same_error_code_without_done() {
        SessionRecord session = sessionService.create(RUN_ID + "-conflict-stream", "冲突流式");
        AgentTask seeded = seedTask(session, TaskState.SUSPENDED, null);
        MODEL_REQUESTS.clear();
        WIKI_REQUESTS.clear();

        ResponseEntity<String> response = restTemplate.postForEntity("/api/chat/stream", request(
                RUN_ID + "-trace-conflict-stream", session.sessionId(), "继续执行"), String.class);

        assertThat(response.getBody()).contains("event:error", "\"code\":\"TASK_SUSPENDED\"")
                .doesNotContain("event:done");
        assertThat(taskStore.getOwned(seeded.taskId(), session.sessionId()).state()).isEqualTo(TaskState.SUSPENDED);
        assertThat(MODEL_REQUESTS).isEmpty();
    }

    @Test
    void long_session_id_creates_session_with_bounded_anonymous_user_id() {
        String longSession = (RUN_ID + "-" + "s".repeat(80)).substring(0, 60);

        ResponseEntity<Map> response = restTemplate.postForEntity("/api/chat",
                request(RUN_ID + "-trace-long-session", longSession, "请输出 lua 示例"), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sessionRepository.find(longSession)).get()
                .extracting(SessionRecord::userId)
                .satisfies(userId -> assertThat((String) userId).startsWith("anonymous-")
                        .hasSizeLessThanOrEqualTo(64));
    }

    @Test
    void stream_session_header_mismatch_reports_invalid_request() {
        SessionRecord session = sessionService.create(RUN_ID + "-mismatch", "头不匹配");
        MODEL_REQUESTS.clear();
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Trace-Id", RUN_ID + "-trace-mismatch");
        headers.add("X-Session-Id", "other-" + session.sessionId());

        ResponseEntity<String> response = restTemplate.postForEntity("/api/chat/stream",
                new HttpEntity<>(Map.of("sessionId", session.sessionId(), "message", "你好"), headers),
                String.class);

        assertThat(response.getBody()).contains("\"code\":\"INVALID_REQUEST\"").doesNotContain("event:done");
        assertThat(MODEL_REQUESTS).isEmpty();
    }

    private void assertConflict(TaskState state, WaitReason reason, String errorCode) {
        SessionRecord session = sessionService.create(RUN_ID.substring(0, 8) + "-" + errorCode, "冲突");
        AgentTask seeded = seedTask(session, state, reason);
        MODEL_REQUESTS.clear();
        WIKI_REQUESTS.clear();

        ResponseEntity<Map> response = restTemplate.postForEntity("/api/chat", request(
                RUN_ID + "-trace-" + errorCode, session.sessionId(), "继续执行"), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).containsEntry("error", errorCode);
        AgentTask after = taskStore.getOwned(seeded.taskId(), session.sessionId());
        assertThat(after.state()).isEqualTo(seeded.state());
        assertThat(after.waitReason()).isEqualTo(seeded.waitReason());
        assertThat(MODEL_REQUESTS).isEmpty();
        assertThat(WIKI_REQUESTS).isEmpty();
        assertThat(writeStepCount(seeded.taskId())).isZero();
    }

    private AgentTask seedTask(SessionRecord session, TaskState state, WaitReason reason) {
        String taskId = "seed-" + UUID.randomUUID();
        taskStore.create(taskId, session.sessionId(), session.userId(), "CHAT", "seed");
        taskStore.transition(taskId, TaskEvent.START, null, 0);
        if (state == TaskState.SUSPENDED) {
            taskStore.transition(taskId, TaskEvent.SUSPEND, null, 0);
        }
        if (state == TaskState.WAITING_CONFIRM) {
            taskStore.transition(taskId, TaskEvent.CLARIFY, reason, 0);
        }
        return taskStore.getOwned(taskId, session.sessionId());
    }

    private long writeStepCount(String taskId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM agent_write_step WHERE task_id = ?", Long.class, taskId);
        return count == null ? 0 : count;
    }

    @Test
    void project_context_selection_reaches_the_real_model_prompt() {
        SessionRecord session = sessionService.create(RUN_ID + "-context", "兼容上下文");

        restTemplate.postForEntity("/api/chat", request(
                RUN_ID + "-trace-context", session.sessionId(), "分析这段代码"), Map.class);

        assertThat(MODEL_REQUESTS)
                .anySatisfy(prompt -> assertThat(prompt).contains("ac.createImage", "当前代码语言: JavaScript"));
    }

    private void flush() {
        eventWriter.flush(Duration.ofSeconds(5));
    }

    private long jobCount(String sessionId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM memory_extraction_job WHERE session_id = ?", Long.class, sessionId);
        return count == null ? 0 : count;
    }

    private static HttpEntity<Map<String, String>> request(String traceId, String sessionId, String message) {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Trace-Id", traceId);
        headers.add("X-Session-Id", sessionId);
        return new HttpEntity<>(Map.of("sessionId", sessionId, "message", message), headers);
    }

    private static String currentInput(String request) {
        int start = request.indexOf("【当前用户输入】");
        if (start < 0) {
            return request;
        }
        int end = request.indexOf("</current_input>", start);
        return request.substring(start, end < 0 ? request.length() : end);
    }

    private static String content(String text) {
        return "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"" + escape(text) + "\"}}]}";
    }

    private static String toolCall(String name, String arguments) {
        return "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"tool_calls\":[{\"id\":\"call-1\","
                + "\"type\":\"function\",\"function\":{\"name\":\"" + name + "\",\"arguments\":\""
                + arguments + "\"}}]}}]}";
    }

    private static String presentDocumentArguments() {
        String markdown = """
                # 角色面板改造需求文档

                ## 需求背景与目标
                改造角色面板。

                ## 原始需求与澄清结论
                用户要求按 2.0 版本修改角色面板。

                ## 功能范围与非目标
                只处理角色面板，不处理背包。

                ## 关键代码与 API 平台版本
                ac.createImage 用于创建图片，平台版本 2.0。

                ## 历史背景与可复用方案
                复用已有图片资源。

                ## 交互与边界条件
                点击角色后刷新面板。

                ## 实施步骤与影响范围
                修改角色面板事件与图片引用。

                ## 验收标准
                角色面板可正常打开并显示图片。

                ## wiki-Agent 来源列表
                image-api.md

                ## 未验证假设与缺失信息
                无。
                """;
        String argumentsJson = "{\"markdown\":\"" + escape(markdown)
                + "\",\"sources\":[{\"docId\":\"doc-image\"}],\"assumptions\":[]}";
        return escape(argumentsJson);
    }

    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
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

    private static void respond(HttpExchange exchange, int status, String contentType, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        } finally {
            exchange.close();
        }
    }

    static class RecordingSender extends SseSender {
        private final List<String> events = new CopyOnWriteArrayList<>();

        RecordingSender() {
            super(new SseEmitter());
        }

        @Override
        public boolean send(String event, Object data) {
            events.add(event);
            return !"delta".equals(event);
        }
    }

    @TestConfiguration
    static class EditorContextConfiguration {
        @Bean
        @Primary
        EditorBridge fixedEditorBridge() {
            return new EditorBridge() {
                @Override
                public CursorContext getCursorContext() {
                    return new CursorContext("script.lua", new Position(0, 0));
                }

                @Override
                public Selection getSelection() {
                    return new Selection(new Position(0, 0),
                            new Position(0, SELECTED_CODE.length()), SELECTED_CODE);
                }

                @Override
                public List<ProjectSymbol> listProjectSymbols() {
                    return List.of();
                }

                @Override
                public InsertResult insertAt(Position position, String code) {
                    return new InsertResult(true, position);
                }

                @Override
                public InsertResult replaceRange(Position start, Position end, String code) {
                    return new InsertResult(true, start);
                }

                @Override
                public RegisterResult registerVariable(VariableSpec spec) {
                    return new RegisterResult(true);
                }

                @Override
                public RegisterResult registerPsdUi(UiRegistration registration) {
                    return new RegisterResult(true);
                }

                @Override
                public boolean unregisterVariable(String name) {
                    return true;
                }

                @Override
                public String getDocument() {
                    return SELECTED_CODE;
                }
            };
        }
    }
}
