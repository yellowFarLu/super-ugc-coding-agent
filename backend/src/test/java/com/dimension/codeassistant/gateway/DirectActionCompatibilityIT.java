package com.dimension.codeassistant.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dimension.codeassistant.agent.model.AgentAction;
import com.dimension.codeassistant.agent.model.AgentModelRequest;
import com.dimension.codeassistant.agent.model.AgentModelResponse;
import com.dimension.codeassistant.agent.runtime.DirectUserActionAdapter;
import com.dimension.codeassistant.agent.runtime.StartTask;
import com.dimension.codeassistant.agent.runtime.UnifiedAgentRuntime;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.agent.tool.ToolCommand;
import com.dimension.codeassistant.agent.tool.ToolResult;
import com.dimension.codeassistant.apply.ApplyRecordRepository;
import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.model.Selection;
import com.dimension.codeassistant.observability.AsyncEventWriter;
import com.dimension.codeassistant.observability.EventRepository;
import com.dimension.codeassistant.observability.TraceEvent;
import com.dimension.codeassistant.orchestration.ModelClient;
import com.dimension.codeassistant.psd.PsdFixtures;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionService;
import com.dimension.codeassistant.snapshot.SnapshotRepository;
import com.dimension.codeassistant.taskplan.TaskState;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 已有页面直接提交的兼容性回归：原样调用 PSD / 模板 / apply / 运行时 / 编辑器动作的旧 URL 与必填参数，
 * 断言旧响应字段、确认与冲突状态码、审计、快照与运行时结果保持不变。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password=",
        "spring.datasource.hikari.maximum-pool-size=2",
        "spring.datasource.hikari.minimum-idle=0"
})
@AutoConfigureMockMvc
class DirectActionCompatibilityIT {

    private static final String USER_ID = "direct-action-user";
    private static final String PROJECT_ID = "direct-action-it";
    private static final String JS_CODE = "const hp = 10;\nfunction heal() {\n  console.log(hp);\n}\n";
    private static final String EDITOR_ANSWER = "这段 JavaScript 代码定义了 heal 函数并打印 hp。";

    private static final Process HOST;
    private static final Path PROJECT_DIR;
    private static final int PORT;

    static {
        try {
            PROJECT_DIR = Path.of("target", "direct-action-it-" + System.nanoTime()).toAbsolutePath();
            Files.createDirectories(PROJECT_DIR);
            PORT = freePort();
            Path editorHostDir = Path.of("..", "editor-host").toAbsolutePath().normalize();
            ProcessBuilder builder = new ProcessBuilder("node", "server.mjs")
                    .directory(editorHostDir.toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD);
            builder.environment().put("EDITOR_PORT", Integer.toString(PORT));
            builder.environment().put("EDITOR_PROJECT_DIR", PROJECT_DIR.toString());
            HOST = builder.start();
            HOST.getOutputStream().close();
            waitForPort(PORT);
        } catch (Exception ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    @DynamicPropertySource
    static void editorProperties(DynamicPropertyRegistry registry) {
        registry.add("assistant.editor.ws-url", () -> "ws://127.0.0.1:" + PORT + "/editor");
        registry.add("assistant.editor.project-dir", () -> PROJECT_DIR.toString());
        registry.add("assistant.project-id", () -> PROJECT_ID);
    }

    @AfterAll
    static void stopHost() throws InterruptedException {
        HOST.destroy();
        HOST.waitFor(5, TimeUnit.SECONDS);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private SessionService sessionService;

    @MockitoSpyBean
    private EditorBridge editorBridge;

    @Autowired
    private DirectUserActionAdapter adapter;

    @Autowired
    private UnifiedAgentRuntime runtime;

    @Autowired
    private AgentTaskStore taskStore;

    @Autowired
    private ApplyRecordRepository applyRecords;

    @Autowired
    private SnapshotRepository snapshots;

    @Autowired
    private EventRepository eventRepository;

    @Autowired
    private AsyncEventWriter eventWriter;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ScriptedModelClient modelClient;

    @BeforeEach
    void reset() throws Exception {
        for (String table : List.of("historical_event_job", "memory_extraction_job",
                "agent_write_step", "agent_handoff_node", "agent_handoff_data_ref", "agent_handoff_abandoned_path",
                "agent_handoff", "task_checkpoint", "agent_task_event", "agent_task_document",
                "agent_task", "agent_session_lock")) {
            jdbcTemplate.update("DELETE FROM " + table);
        }
        applyRecords.deleteAll();
        snapshots.deleteAll();
        sendEditorOp("setDocument", "{\"content\":\"\"}");
        sendEditorOp("setCursor", "{\"line\":0,\"character\":0}");
        Files.writeString(PROJECT_DIR.resolve("script.lua"), "", StandardCharsets.UTF_8);
        Files.writeString(PROJECT_DIR.resolve("project.json"),
                "{\"variables\":[],\"functions\":[],\"assets\":[],\"ui\":[]}", StandardCharsets.UTF_8);
        modelClient.reset();
    }

    @Test
    void psd_parse_and_generate_ui_keep_legacy_response_and_write_editor() throws Exception {
        byte[] psd = PsdFixtures.writeRgb(8, 6, List.of(
                new PsdFixtures.LayerSpec("button_ok", false),
                new PsdFixtures.LayerSpec("background", true)));
        MockMultipartFile file = new MockMultipartFile("file", "ui.psd",
                "image/vnd.adobe.photoshop", psd);

        mockMvc.perform(multipart("/api/psd/parse").file(file).param("sessionId", "psd-compat-parse")
                        .header("X-Trace-Id", "trace-psd-parse"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.width").value(8))
                .andExpect(jsonPath("$.height").value(6))
                .andExpect(jsonPath("$.layerCount").value(2))
                .andExpect(jsonPath("$.layers").isArray())
                .andExpect(jsonPath("$.documentId").exists())
                .andExpect(jsonPath("$.previews").isArray());

        String uiName = "compat_ui";
        var generated = mockMvc.perform(multipart("/api/psd/generate-ui").file(file)
                        .param("indices", "0")
                        .param("assetDirectory", "assets/" + uiName)
                        .param("typeOverrides", "{\"0\":\"BUTTON\"}")
                        .param("sessionId", "psd-compat-generate")
                        .header("X-Trace-Id", "trace-psd-generate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.uiName").value(uiName))
                .andExpect(jsonPath("$.generatedCode").exists())
                .andExpect(jsonPath("$.slices[0].classification").value("BUTTON"))
                .andReturn();
        JsonNode generatedBody = objectMapper.readTree(
                generated.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(generatedBody.path("inserted").asBoolean())
                .as("PSD 回写编辑器结果: %s", generatedBody).isTrue();
        assertThat(editorBridge.getDocument()).contains("ac.createOption", "inlayer: \"" + uiName + "\"");
    }

    @Test
    void template_assemble_keeps_confirmation_conflict_and_real_snapshot() throws Exception {
        String sessionId = "template-compat";
        mockMvc.perform(post("/assistant/templates/assemble")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Trace-Id", "trace-template-unconfirmed")
                        .content(assembleBody(sessionId, "legacyHp", false)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONFIRMATION_REQUIRED"));
        assertThat(editorBridge.getDocument()).isEmpty();
        assertThat(applyRecords.count()).isZero();

        Files.writeString(PROJECT_DIR.resolve("project.json"), """
                {"variables":[{"name":"hp","type":"number","initialValue":100}],
                 "functions":[],"assets":[],"ui":[]}
                """, StandardCharsets.UTF_8);
        mockMvc.perform(post("/assistant/templates/assemble")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Trace-Id", "trace-template-conflict")
                        .content(assembleBody(sessionId, "hp", true)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONFLICT"))
                .andExpect(jsonPath("$.conflicts[0]").value(org.hamcrest.Matchers.containsString("DUPLICATE_VARIABLE")));
        assertThat(editorBridge.getDocument()).isEmpty();

        Files.writeString(PROJECT_DIR.resolve("project.json"),
                "{\"variables\":[],\"functions\":[],\"assets\":[],\"ui\":[]}", StandardCharsets.UTF_8);
        mockMvc.perform(post("/assistant/templates/assemble")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Trace-Id", "trace-template-ok")
                        .content(assembleBody(sessionId, "legacyHp", true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(true))
                .andExpect(jsonPath("$.renderedCode").value("local legacyHp = 100\n"))
                .andExpect(jsonPath("$.snapshotId").isNotEmpty())
                .andExpect(jsonPath("$.applyRecordId").isNotEmpty());
        assertThat(editorBridge.getDocument()).isEqualTo("local legacyHp = 100\n");
        assertThat(snapshots.list(PROJECT_ID)).hasSize(1);
        assertThat(applyRecords.count()).isEqualTo(1);
        assertThat(applyRecords.latestStatus()).isEqualTo("APPLIED");
    }

    @Test
    void apply_keeps_confirmation_conflict_and_emits_adopt_audit_event() throws Exception {
        String traceId = "trace-apply-" + UUID.randomUUID();

        mockMvc.perform(post("/assistant/apply")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Trace-Id", traceId + "-unconfirmed")
                        .header("X-Session-Id", "apply-compat")
                        .content(applyBody("apply-compat", "unconfirmedHp", false)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONFIRMATION_REQUIRED"));
        assertThat(editorBridge.getDocument()).isEmpty();
        assertThat(applyRecords.count()).isZero();

        Files.writeString(PROJECT_DIR.resolve("project.json"), """
                {"variables":[{"name":"hp","type":"number","initialValue":100}],
                 "functions":[],"assets":[],"ui":[]}
                """, StandardCharsets.UTF_8);
        mockMvc.perform(post("/assistant/apply")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Trace-Id", traceId + "-conflict")
                        .header("X-Session-Id", "apply-compat")
                        .content(applyBody("apply-compat", "hp", true)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONFLICT"))
                .andExpect(jsonPath("$.conflicts[0]").value(org.hamcrest.Matchers.containsString("DUPLICATE_VARIABLE")));

        Files.writeString(PROJECT_DIR.resolve("project.json"),
                "{\"variables\":[],\"functions\":[],\"assets\":[],\"ui\":[]}", StandardCharsets.UTF_8);
        mockMvc.perform(post("/assistant/apply")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Trace-Id", traceId)
                        .header("X-Session-Id", "apply-compat")
                        .content(applyBody("apply-compat", "adoptHp", true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(true))
                .andExpect(jsonPath("$.snapshotId").isNotEmpty())
                .andExpect(jsonPath("$.applyRecordId").isNotEmpty());
        assertThat(editorBridge.getDocument()).isEqualTo("local adoptHp = 1\n");
        assertThat(snapshots.list(PROJECT_ID)).hasSize(1);
        assertThat(applyRecords.count()).isEqualTo(1);

        eventWriter.flush(Duration.ofSeconds(5));
        List<TraceEvent> recorded = eventRepository.findByTraceId(traceId);
        assertThat(recorded).anyMatch(event -> "ADOPT".equals(event.stage()));
    }

    @Test
    void runtime_run_keeps_language_stdout_and_editor_fallback() throws Exception {
        ResponseEntity<Map> js = restTemplate.postForEntity("/api/editor/run",
                new HttpEntity<>(Map.of("code", "console.log('js-ok')", "timeoutMs", 2000)), Map.class);
        assertThat(js.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(js.getBody()).containsEntry("language", "js").containsEntry("ok", true);
        assertThat((String) js.getBody().get("stdout")).contains("js-ok");

        ResponseEntity<Map> lua = restTemplate.postForEntity("/api/editor/run",
                new HttpEntity<>(Map.of("code", "print('lua-ok')")), Map.class);
        assertThat(lua.getBody()).containsEntry("language", "lua");
        assertThat((String) lua.getBody().get("stdout")).contains("lua-ok");

        Files.writeString(PROJECT_DIR.resolve("script.lua"), "console.log('editor-ok')\n", StandardCharsets.UTF_8);
        ResponseEntity<Map> fromEditor = restTemplate.postForEntity("/api/editor/run",
                new HttpEntity<>(Map.of()), Map.class);
        assertThat(fromEditor.getBody()).containsEntry("language", "js");
        assertThat((String) fromEditor.getBody().get("stdout")).contains("editor-ok");

        ResponseEntity<Map> unsupported = restTemplate.postForEntity("/api/editor/run",
                new HttpEntity<>(Map.of("code", "print(1)", "language", "python")), Map.class);
        assertThat(unsupported.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(unsupported.getBody()).containsEntry("error", "INVALID_ARGUMENTS");
    }

    @Test
    void editor_actions_go_through_runtime_with_legacy_content_stream_and_language() throws Exception {
        SessionRecord session = sessionService.create(USER_ID, "编辑器兼容");
        Files.writeString(PROJECT_DIR.resolve("script.lua"), JS_CODE, StandardCharsets.UTF_8);
        setEditorSelection(1, 0, 3, 0);
        Selection selection = editorBridge.getSelection();
        assertThat(selection.start()).isEqualTo(new com.dimension.codeassistant.context.model.Position(1, 0));
        assertThat(selection.end()).isEqualTo(new com.dimension.codeassistant.context.model.Position(3, 0));
        assertThat(selection.text()).contains("function heal() {", "console.log(hp);");

        ResponseEntity<Map> analyze = restTemplate.postForEntity("/api/editor/analyze",
                editorRequest(session.sessionId(), "analyze-trace", "script"), Map.class);
        assertThat(analyze.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(analyze.getBody()).containsEntry("content", EDITOR_ANSWER);
        String analyzePrompt = modelClient.lastPrompt();
        assertThat(analyzePrompt).contains("function heal()", "```javascript", "请解读以上 JavaScript");

        ResponseEntity<Map> optimize = restTemplate.postForEntity("/api/editor/optimize",
                editorRequest(session.sessionId(), "optimize-trace", "script"), Map.class);
        assertThat(optimize.getBody()).containsEntry("content", EDITOR_ANSWER);
        assertThat(modelClient.lastPrompt()).contains("请优化以上 JavaScript");

        ResponseEntity<Map> correct = restTemplate.postForEntity("/api/editor/correct",
                editorRequest(session.sessionId(), "correct-trace", "script"), Map.class);
        assertThat(correct.getBody()).containsEntry("content", EDITOR_ANSWER);
        assertThat(modelClient.lastPrompt()).contains("请检查以上 JavaScript");

        ResponseEntity<String> stream = restTemplate.postForEntity("/api/editor/analyze/stream",
                editorRequest(session.sessionId(), "analyze-stream-trace", "script"), String.class);
        assertThat(stream.getStatusCode()).isEqualTo(HttpStatus.OK);
        String body = stream.getBody();
        assertThat(body).contains("event:meta", "event:delta", "event:done", EDITOR_ANSWER);
        assertThat(body.indexOf("event:meta")).isLessThan(body.indexOf("event:delta"));
        assertThat(body.indexOf("event:delta")).isLessThan(body.indexOf("event:done"));
        assertThat(body).doesNotContain("event:task", "event:scope", "event:tool",
                "event:document", "event:permission");

        setEditorSelection(0, 0, 0, 0);
        modelClient.reset();
        restTemplate.postForEntity("/api/editor/analyze",
                editorRequest(session.sessionId(), "analyze-full-trace", "script"), Map.class);
        assertThat(modelClient.lastPrompt()).contains("const hp = 10;", "```javascript");
    }

    @Test
    void direct_actions_succeed_while_chat_task_waits_and_persist_tool_events() throws Exception {
        SessionRecord session = sessionService.create(USER_ID, "活跃聊天任务");
        modelClient.actions(askUser("需要我继续吗？"));
        var waiting = runtime.start(new StartTask(session.sessionId(), "CHAT", "【澄清】先问一个关键问题",
                "script", null, null), (event, payload) -> true);
        assertThat(waiting.state()).isEqualTo(TaskState.WAITING_CONFIRM);

        byte[] psd = PsdFixtures.writeRgb(6, 4, List.of(
                new PsdFixtures.LayerSpec("button_ok", false),
                new PsdFixtures.LayerSpec("background", true)));
        MockMultipartFile file = new MockMultipartFile("file", "active.psd",
                "image/vnd.adobe.photoshop", psd);

        mockMvc.perform(multipart("/api/psd/parse").file(file)
                        .param("sessionId", session.sessionId())
                        .header("X-Trace-Id", "active-psd-parse"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.layerCount").value(2));

        mockMvc.perform(multipart("/api/psd/generate-ui").file(file)
                        .param("indices", "0")
                        .param("assetDirectory", "assets/active_ui")
                        .param("sessionId", session.sessionId())
                        .header("X-Trace-Id", "active-psd-generate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.uiName").value("active_ui"))
                .andExpect(jsonPath("$.inserted").value(true));

        mockMvc.perform(post("/assistant/templates/assemble")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Trace-Id", "active-template")
                        .content(assembleBody(session.sessionId(), "activeHp", true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(true));

        mockMvc.perform(post("/assistant/apply")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Trace-Id", "active-apply")
                        .content(applyBody(session.sessionId(), "activeAtk", true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(true));

        ResponseEntity<Map> run = restTemplate.postForEntity("/api/editor/run",
                new HttpEntity<>(Map.of("sessionId", session.sessionId(), "code", "print('active-ok')")), Map.class);
        assertThat(run.getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(taskStore.findActive(session.sessionId())).hasValueSatisfying(task ->
                assertThat(task.state()).isEqualTo(TaskState.WAITING_CONFIRM));

        List<String> sources = jdbcTemplate.queryForList(
                "SELECT DISTINCT source FROM agent_task WHERE session_id LIKE 'direct:%'", String.class);
        assertThat(sources).contains("psd_parse", "psd_generate_ui", "template_assemble",
                "apply_patch", "runtime_run");
        Long toolEvents = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM agent_task_event e JOIN agent_task t ON t.task_id = e.task_id
                WHERE t.session_id LIKE 'direct:%' AND e.type = 'TOOL_CALL'
                """, Long.class);
        assertThat(toolEvents).isGreaterThanOrEqualTo(5L);
    }

    @Test
    void concurrent_psd_parse_in_same_session_both_succeed() throws Exception {
        Path psd = Files.createTempFile("concurrent-psd-", ".psd");
        try {
            Files.write(psd, PsdFixtures.writeRgb(5, 5,
                    List.of(new PsdFixtures.LayerSpec("背景", false))));
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Callable<ToolResult> parse = () -> adapter.executeWithResult(
                        new StartTask("concurrent-psd-session", "psd_parse", "并发解析",
                                null, null, null, null, null),
                        new ToolCommand(null, "direct",
                                objectMapper.createObjectNode().put("path", psd.toString())),
                        (event, payload) -> true).toolResult();
                Future<ToolResult> first = pool.submit(parse);
                Future<ToolResult> second = pool.submit(parse);
                assertThat(first.get(30, TimeUnit.SECONDS).status()).isEqualTo(ToolResult.Status.OK);
                assertThat(second.get(30, TimeUnit.SECONDS).status()).isEqualTo(ToolResult.Status.OK);
            } finally {
                pool.shutdownNow();
            }

            Long tasks = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM agent_task WHERE session_id LIKE 'direct:psd_parse:%'", Long.class);
            assertThat(tasks).isEqualTo(2L);
            Long toolEvents = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM agent_task_event e JOIN agent_task t ON t.task_id = e.task_id
                    WHERE t.session_id LIKE 'direct:psd_parse:%' AND e.type = 'TOOL_CALL'
                    """, Long.class);
            assertThat(toolEvents).isEqualTo(2L);
        } finally {
            Files.deleteIfExists(psd);
        }
    }

    @Test
    void apply_same_turn_replays_without_duplicate_editor_write() throws Exception {
        String sessionId = "apply-idempotent";
        String body = applyBody(sessionId, "idemHp", true, "fixed-turn-" + UUID.randomUUID());

        var first = mockMvc.perform(post("/assistant/apply")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Trace-Id", "idem-first")
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode firstBody = objectMapper.readTree(
                first.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(firstBody.path("applied").asBoolean()).isTrue();
        assertThat(editorBridge.getDocument()).isEqualTo("local idemHp = 1\n");

        var second = mockMvc.perform(post("/assistant/apply")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Trace-Id", "idem-second")
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode secondBody = objectMapper.readTree(
                second.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(secondBody).isEqualTo(firstBody);
        assertThat(editorBridge.getDocument()).isEqualTo("local idemHp = 1\n");
        assertThat(applyRecords.count()).isEqualTo(1);
        assertThat(snapshots.list(PROJECT_ID)).hasSize(1);
        Long applyTasks = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM agent_task WHERE session_id LIKE 'direct:apply_patch:%'", Long.class);
        assertThat(applyTasks).isEqualTo(1L);
        verify(editorBridge, times(1)).insertAt(any(), any());
    }

    private static AgentModelResponse askUser(String question) {
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.ASK_USER, "ask_user",
                JsonNodeFactory.instance.objectNode().put("question", question), question)), null);
    }

    private HttpEntity<Map<String, String>> editorRequest(String sessionId, String traceId, String scope) {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Trace-Id", traceId);
        headers.add("X-Session-Id", sessionId);
        return new HttpEntity<>(Map.of("sessionId", sessionId, "scope", scope), headers);
    }

    private String assembleBody(String sessionId, String varName, boolean confirmed) {
        return "{\"userId\":\"" + USER_ID + "\",\"sessionId\":\"" + sessionId + "\",\"turnId\":\"turn-"
                + UUID.randomUUID() + "\",\"templateId\":\"character_status\",\"params\":{\"varName\":\""
                + varName + "\"},\"confirmed\":" + confirmed + "}";
    }

    private String applyBody(String sessionId, String variable, boolean confirmed) {
        return applyBody(sessionId, variable, confirmed, "turn-" + UUID.randomUUID());
    }

    private String applyBody(String sessionId, String variable, boolean confirmed, String turnId) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("userId", USER_ID);
        body.put("sessionId", sessionId);
        body.put("turnId", turnId);
        ObjectNode patch = body.putObject("patch");
        patch.put("targetFile", "script.lua");
        patch.putObject("start").put("line", 0).put("character", 0);
        patch.putObject("end").put("line", 0).put("character", 0);
        patch.put("oldCode", "");
        patch.put("newCode", "local " + variable + " = 1\n");
        patch.putArray("declaredVariables").addObject()
                .put("name", variable).put("type", "number").put("initialValue", "1");
        patch.putArray("referencedSymbols");
        body.put("confirmed", confirmed);
        return body.toString();
    }

    private static void setEditorSelection(int startLine, int startCharacter, int endLine, int endCharacter)
            throws Exception {
        sendEditorOp("setSelection", "{\"start\":{\"line\":" + startLine + ",\"character\":" + startCharacter
                + "},\"end\":{\"line\":" + endLine + ",\"character\":" + endCharacter + "}}");
    }

    private static void sendEditorOp(String op, String payload) throws Exception {
        SelectionListener listener = new SelectionListener();
        WebSocket socket = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + PORT + "/editor"), listener)
                .get(5, TimeUnit.SECONDS);
        socket.sendText("{\"id\":\"" + op + "\",\"op\":\"" + op + "\",\"payload\":" + payload + "}", true)
                .get(5, TimeUnit.SECONDS);
        listener.reply.get(5, TimeUnit.SECONDS);
        socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(5, TimeUnit.SECONDS);
    }

    static class SelectionListener implements WebSocket.Listener {
        private final StringBuilder buffer = new StringBuilder();
        private final CompletableFuture<String> reply = new CompletableFuture<>();

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                reply.complete(buffer.toString());
                buffer.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            reply.completeExceptionally(error);
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void waitForPort(int port) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            try (var ignored = new java.net.Socket("127.0.0.1", port)) {
                return;
            } catch (IOException ex) {
                Thread.sleep(100);
            }
        }
        throw new IllegalStateException("editor-host did not start on port " + port);
    }

    @TestConfiguration
    static class ModelConfiguration {
        @Bean
        @Primary
        ScriptedModelClient scriptedModelClient() {
            return new ScriptedModelClient();
        }
    }

    static class ScriptedModelClient implements ModelClient {
        private final Queue<AgentModelResponse> responses = new ArrayDeque<>();
        private final List<String> prompts = new ArrayList<>();

        void actions(AgentModelResponse response) {
            responses.add(response);
        }

        void reset() {
            responses.clear();
            prompts.clear();
        }

        String lastPrompt() {
            return prompts.isEmpty() ? "" : prompts.get(prompts.size() - 1);
        }

        @Override
        public AgentModelResponse completeActions(AgentModelRequest request) {
            prompts.add(request.prompt());
            String content = request.prompt().contains("【工程上下文】") ? EDITOR_ANSWER : "默认回答";
            AgentModelResponse scripted = responses.poll();
            if (scripted != null) {
                return scripted;
            }
            return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.FINAL_RESPONSE,
                    null, null, content)), null);
        }

        @Override
        public Completion complete(String prompt) {
            if (prompt.contains("【工程上下文】")) {
                prompts.add(prompt);
                return new Completion(EDITOR_ANSWER, new Usage(1L, 1L, 2L, BigDecimal.ZERO));
            }
            return new Completion("{\"memories\":[]}", new Usage(1L, 1L, 2L, BigDecimal.ZERO));
        }
    }
}
