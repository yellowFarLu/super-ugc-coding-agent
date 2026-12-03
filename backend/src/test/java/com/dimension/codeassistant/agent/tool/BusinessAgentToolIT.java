package com.dimension.codeassistant.agent.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;

import com.dimension.codeassistant.agent.model.AgentAction;
import com.dimension.codeassistant.agent.model.AgentModelRequest;
import com.dimension.codeassistant.agent.model.AgentModelResponse;
import com.dimension.codeassistant.agent.runtime.ConfirmDocument;
import com.dimension.codeassistant.agent.runtime.AnswerQuestion;
import com.dimension.codeassistant.agent.runtime.ResponseSink;
import com.dimension.codeassistant.agent.runtime.StartTask;
import com.dimension.codeassistant.agent.runtime.TaskResult;
import com.dimension.codeassistant.agent.runtime.UnifiedAgentRuntime;
import com.dimension.codeassistant.agent.task.AgentTask;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.agent.task.WaitReason;
import com.dimension.codeassistant.apply.ApplyRecordRepository;
import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.knowledge.KnowledgeResult;
import com.dimension.codeassistant.knowledge.KnowledgeSource;
import com.dimension.codeassistant.knowledge.KnowledgeToolProvider;
import com.dimension.codeassistant.memory.ShortTermTurnStore;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.orchestration.EditorActionService;
import com.dimension.codeassistant.orchestration.ModelClient;
import com.dimension.codeassistant.psd.PsdFixtures;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionService;
import com.dimension.codeassistant.snapshot.SnapshotRepository;
import com.dimension.codeassistant.taskplan.TaskState;
import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * 业务工具统一接入：真实 MySQL/Redis/Milvus + 真实 editor-host。
 * 断言只读 PSD 不需要文档、Agent 写入被文档门拦截且不产生副作用、确认后复用现有写链路、
 * 工具结果回传模型后可继续追问。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password=",
        "spring.datasource.hikari.maximum-pool-size=2",
        "spring.datasource.hikari.minimum-idle=0"
})
class BusinessAgentToolIT {

    private static final String USER_ID = "business-tool-it-user";
    private static final String PROJECT_ID = "business-tool-it";
    private static final String EDITOR_CODE = "const hp = 10;\nfunction heal() {\n  console.log(hp);\n}\n";
    private static final String EDITOR_ANSWER = "这段 JavaScript 代码定义了 heal 函数并打印 hp。";
    private static final Process HOST;
    private static final Path PROJECT_DIR;
    private static final int PORT;

    static {
        try {
            PROJECT_DIR = Path.of("target", "business-tool-it-" + System.nanoTime()).toAbsolutePath();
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
        registry.add("assistant.project-id", () -> PROJECT_ID);
    }

    @AfterAll
    static void stopHost() throws InterruptedException {
        HOST.destroy();
        HOST.waitFor(5, TimeUnit.SECONDS);
    }

    @Autowired
    private UnifiedAgentRuntime runtime;

    @Autowired
    private SessionService sessionService;

    @Autowired
    private ApplyRecordRepository applyRecords;

    @Autowired
    private SnapshotRepository snapshots;

    @Autowired
    private EditorBridge editorBridge;

    @Autowired
    private ToolRegistry toolRegistry;

    @Autowired
    private ScriptedModelClient modelClient;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EditorActionService editorActionService;

    @Autowired
    private ShortTermTurnStore turnStore;

    @Autowired
    private AgentTaskStore taskStore;

    @MockitoSpyBean
    private KnowledgeToolProvider knowledgeToolProvider;

    @BeforeEach
    void reset() throws IOException {
        for (String table : List.of("historical_event_job", "memory_extraction_job",
                "agent_write_step", "agent_handoff_node", "agent_handoff_data_ref", "agent_handoff_abandoned_path",
                "agent_handoff", "task_checkpoint", "agent_task_event", "agent_task_document",
                "agent_task", "agent_session_lock")) {
            jdbcTemplate.update("DELETE FROM " + table);
        }
        applyRecords.deleteAll();
        snapshots.deleteAll();
        Files.writeString(PROJECT_DIR.resolve("script.lua"), "", StandardCharsets.UTF_8);
        Files.writeString(PROJECT_DIR.resolve("project.json"),
                "{\"variables\":[],\"functions\":[],\"assets\":[],\"ui\":[]}", StandardCharsets.UTF_8);
        var keys = redisTemplate.keys("assistant:memory:short:turns:*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
        modelClient.reset();
        toolRegistry.register(ToolDefinition.of(TemplateAgentTool.NAME, ToolPermission.WRITE).allowFor(USER_ID));
        toolRegistry.register(ToolDefinition.of(ApplyPatchAgentTool.NAME, ToolPermission.WRITE).allowFor(USER_ID));
        toolRegistry.register(ToolDefinition.of(PsdAgentTool.NAME, ToolPermission.WRITE).allowFor(USER_ID));
    }

    @AfterEach
    void clearTrace() {
        com.dimension.codeassistant.observability.TraceContext.clear();
    }

    @Test
    void psd_parse_is_read_only_and_runs_without_confirmed_document() throws IOException {
        SessionRecord session = sessionService.create(USER_ID, "PSD 只读");
        Path psd = PROJECT_DIR.resolve("read-only.psd");
        Files.write(psd, PsdFixtures.writeRgb(4, 4, List.of(new PsdFixtures.LayerSpec("按钮", false))));

        modelClient.actions(tool("psd_parse", objectMapper.createObjectNode().put("path", psd.toString())));
        modelClient.actions(finalResponse("已读取 PSD 图层"));

        TaskResult result = runtime.start(start(session, "【PSD解析】请读取这个 PSD 的图层"), new RecordingSink());

        assertThat(result.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(modelClient.prompts.get(1)).contains("状态：OK", "图层 1 个");
        assertThat(documentCount()).isZero();
        assertThat(editorBridge.getDocument()).isEmpty();
        assertThat(applyRecords.count()).isZero();
    }

    @Test
    void agent_writes_are_blocked_by_document_gate_without_editor_side_effects() throws IOException {
        SessionRecord tempSession = sessionService.create(USER_ID, "未确认写入-模板");
        modelClient.actions(tool("template_assemble", objectMapper.createObjectNode()
                .put("templateId", "character_status")
                .set("params", objectMapper.createObjectNode().put("varName", "blockedHp"))));
        modelClient.actions(finalResponse("文档未确认，未写入"));
        TaskResult template = runtime.start(start(tempSession, "【模板写入】请装配角色状态模板"), new RecordingSink());
        assertThat(template.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(modelClient.prompts.get(1)).contains(ToolGateway.DOCUMENT_CONFIRMATION_REQUIRED);
        assertThat(editorBridge.getDocument()).isEmpty();

        modelClient.reset();
        SessionRecord applySession = sessionService.create(USER_ID, "未确认写入-补丁");
        modelClient.actions(tool("apply_patch", applyArguments("local blockedAtk = 1\n")));
        modelClient.actions(finalResponse("文档未确认，未写入"));
        TaskResult apply = runtime.start(start(applySession, "【补丁写入】请写入一段 Lua 代码"), new RecordingSink());
        assertThat(apply.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(modelClient.prompts.get(1)).contains(ToolGateway.DOCUMENT_CONFIRMATION_REQUIRED);
        assertThat(editorBridge.getDocument()).isEmpty();

        modelClient.reset();
        SessionRecord psdSession = sessionService.create(USER_ID, "未确认写入-PSD");
        modelClient.actions(tool("psd_generate_ui", objectMapper.createObjectNode()
                .put("path", PROJECT_DIR.resolve("missing.psd").toString())));
        modelClient.actions(finalResponse("文档未确认，未写入"));
        TaskResult psd = runtime.start(start(psdSession, "【生成UI】请把这个 PSD 转成 UI"), new RecordingSink());
        assertThat(psd.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(modelClient.prompts.get(1)).contains(ToolGateway.DOCUMENT_CONFIRMATION_REQUIRED);

        assertThat(applyRecords.count()).isZero();
        assertThat(snapshots.list(PROJECT_ID)).isEmpty();
        assertThat(writeStepCount()).isZero();
    }

    @Test
    void confirmed_document_reuses_existing_template_and_apply_services() throws IOException {
        stubKnowledge();
        SessionRecord templateSession = sessionService.create(USER_ID, "确认后模板写入");
        modelClient.actions(knowledge("变量注册"));
        modelClient.actions(presentResponse());
        modelClient.actions(tool("template_assemble", objectMapper.createObjectNode()
                .put("templateId", "character_status")
                .set("params", objectMapper.createObjectNode().put("varName", "tplHp"))));
        modelClient.actions(finalResponse("模板已写入编辑器"));

        TaskResult waiting = runtime.start(start(templateSession, "【模板写入】请装配角色状态模板"), new RecordingSink());
        assertThat(waiting.state()).isEqualTo(TaskState.WAITING_CONFIRM);
        assertThat(waiting.waitReason()).isEqualTo(WaitReason.DOCUMENT);

        TaskResult completed = runtime.confirmDocument(
                new ConfirmDocument(waiting.taskId(), templateSession.sessionId(), 1), new RecordingSink());

        assertThat(completed.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(editorBridge.getDocument()).contains("local tplHp = 100");
        assertThat(snapshots.list(PROJECT_ID)).hasSize(1);
        assertThat(applyRecords.count()).isEqualTo(1);
        assertThat(applyRecords.latestStatus()).isEqualTo("APPLIED");
        assertThat(modelClient.prompts.get(modelClient.prompts.size() - 1)).contains("状态：OK");

        resetProject();
        modelClient.reset();
        SessionRecord applySession = sessionService.create(USER_ID, "确认后补丁写入");
        modelClient.actions(knowledge("变量注册"));
        modelClient.actions(presentResponse());
        modelClient.actions(tool("apply_patch", applyArguments("local confirmedAtk = 7\n")));
        modelClient.actions(finalResponse("补丁已写入编辑器"));
        TaskResult applyWaiting = runtime.start(start(applySession, "【补丁写入】请写入一段 Lua 代码"), new RecordingSink());
        assertThat(applyWaiting.waitReason()).isEqualTo(WaitReason.DOCUMENT);

        TaskResult applyCompleted = runtime.confirmDocument(
                new ConfirmDocument(applyWaiting.taskId(), applySession.sessionId(), 1), new RecordingSink());

        assertThat(applyCompleted.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(editorBridge.getDocument()).isEqualTo("local confirmedAtk = 7\n");
        assertThat(applyRecords.count()).isEqualTo(1);
        assertThat(applyRecords.latestStatus()).isEqualTo("APPLIED");
    }

    @Test
    void tool_result_returns_to_loop_and_can_continue_with_ask_user() throws IOException {
        SessionRecord session = sessionService.create(USER_ID, "工具后追问");
        Path psd = PROJECT_DIR.resolve("continue.psd");
        Files.write(psd, PsdFixtures.writeRgb(3, 3, List.of(new PsdFixtures.LayerSpec("背景", false))));

        modelClient.actions(tool("psd_parse", objectMapper.createObjectNode().put("path", psd.toString())));
        modelClient.actions(askUser("需要我继续生成 UI 吗？"));
        TaskResult waiting = runtime.start(start(session, "【PSD解析】请读取图层后再问我"), new RecordingSink());

        assertThat(waiting.state()).isEqualTo(TaskState.WAITING_CONFIRM);
        assertThat(waiting.waitReason()).isEqualTo(WaitReason.QUESTION);
        assertThat(modelClient.prompts.get(1)).contains("状态：OK");

        modelClient.actions(finalResponse("已收到，继续等待你的指令"));
        TaskResult answered = runtime.answer(
                new AnswerQuestion(waiting.taskId(), session.sessionId(), "先不生成"), new RecordingSink());

        assertThat(answered.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(answered.content()).isEqualTo("已收到，继续等待你的指令");
        assertThat(modelClient.prompts.get(modelClient.prompts.size() - 1))
                .contains("【历史追问】需要我继续生成 UI 吗？", "【用户回答】先不生成");
    }

    @Test
    void editor_actions_do_not_write_chat_messages_short_term_turns_or_memory_jobs() throws IOException {
        SessionRecord session = sessionService.create(USER_ID, "编辑器隔离");
        Files.writeString(PROJECT_DIR.resolve("script.lua"), EDITOR_CODE, StandardCharsets.UTF_8);
        modelClient.actions(finalResponse(EDITOR_ANSWER));
        modelClient.actions(finalResponse(EDITOR_ANSWER));
        modelClient.actions(finalResponse(EDITOR_ANSWER));

        int messagesBefore = sessionService.messages(session.sessionId()).size();
        int turnsBefore = turnStore.loadTurns(USER_ID, session.sessionId()).size();
        long memoryJobsBefore = jobCount("memory_extraction_job");
        long historyJobsBefore = jobCount("historical_event_job");

        TraceContext.bind("editor-isolation-trace", session.sessionId());
        assertThat(editorActionService.analyze(session.sessionId(), "script")).isEqualTo(EDITOR_ANSWER);
        assertThat(editorActionService.optimize(session.sessionId(), "script")).isEqualTo(EDITOR_ANSWER);
        assertThat(editorActionService.correct(session.sessionId(), "script")).isEqualTo(EDITOR_ANSWER);

        assertThat(sessionService.messages(session.sessionId())).hasSize(messagesBefore);
        assertThat(turnStore.loadTurns(USER_ID, session.sessionId())).hasSize(turnsBefore);
        assertThat(jobCount("memory_extraction_job")).isEqualTo(memoryJobsBefore);
        assertThat(jobCount("historical_event_job")).isEqualTo(historyJobsBefore);
    }

    @Test
    void editor_action_allows_missing_session_id() throws IOException {
        Files.writeString(PROJECT_DIR.resolve("script.lua"), EDITOR_CODE, StandardCharsets.UTF_8);
        TraceContext.bind("editor-missing-trace", null);

        String content = editorActionService.analyze("missing-session-" + System.nanoTime(), "script");

        assertThat(content).isEqualTo(EDITOR_ANSWER);
    }

    @Test
    void editor_action_succeeds_while_chat_task_waits_for_confirmation() throws IOException {
        SessionRecord session = sessionService.create(USER_ID, "编辑器与聊天并行");
        Files.writeString(PROJECT_DIR.resolve("script.lua"), EDITOR_CODE, StandardCharsets.UTF_8);
        modelClient.actions(askUser("需要我继续吗？"));
        TaskResult waiting = runtime.start(start(session, "【澄清】先问一个关键问题"), new RecordingSink());
        assertThat(waiting.state()).isEqualTo(TaskState.WAITING_CONFIRM);
        assertThat(waiting.waitReason()).isEqualTo(WaitReason.QUESTION);

        TraceContext.bind("editor-chat-wait-trace", session.sessionId());
        assertThat(editorActionService.analyze(session.sessionId(), "script")).isEqualTo(EDITOR_ANSWER);

        AgentTask active = taskStore.findActive(session.sessionId()).orElseThrow();
        assertThat(active.state()).isEqualTo(TaskState.WAITING_CONFIRM);
        assertThat(active.waitReason()).isEqualTo(WaitReason.QUESTION);
    }

    private long jobCount(String table) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return count == null ? 0 : count;
    }

    private StartTask start(SessionRecord session, String message) {
        return new StartTask(session.sessionId(), "CHAT", message, "script", null, "business-tool-project");
    }

    private ObjectNode applyArguments(String newCode) {
        ObjectNode arguments = objectMapper.createObjectNode();
        arguments.put("targetFile", "script.lua");
        arguments.set("start", objectMapper.createObjectNode().put("line", 0).put("character", 0));
        arguments.set("end", objectMapper.createObjectNode().put("line", 0).put("character", 0));
        arguments.put("oldCode", "");
        arguments.put("newCode", newCode);
        var variables = arguments.putArray("declaredVariables");
        String name = newCode.substring("local ".length(), newCode.indexOf(" ="));
        variables.addObject().put("name", name).put("type", "number").put("initialValue", "1");
        arguments.putArray("referencedSymbols");
        return arguments;
    }

    private void stubKnowledge() {
        doReturn(new KnowledgeResult(List.of(new KnowledgeSource(1, "doc-1", 2, 1, "变量注册",
                "artifact-doc-1", 1.0, "doc-1.pdf")), "变量注册", false, KnowledgeResult.HIGH))
                .when(knowledgeToolProvider).search(any());
    }

    private void resetProject() throws IOException {
        Files.writeString(PROJECT_DIR.resolve("script.lua"), "", StandardCharsets.UTF_8);
        Files.writeString(PROJECT_DIR.resolve("project.json"),
                "{\"variables\":[],\"functions\":[],\"assets\":[],\"ui\":[]}", StandardCharsets.UTF_8);
        applyRecords.deleteAll();
        snapshots.deleteAll();
    }

    private long documentCount() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM agent_task_document", Long.class);
        return count == null ? 0 : count;
    }

    private long writeStepCount() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM agent_write_step", Long.class);
        return count == null ? 0 : count;
    }

    private static AgentModelResponse knowledge(String query) {
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.KNOWLEDGE_SEARCH, "knowledge_search",
                JsonNodeFactory.instance.objectNode().put("query", query).put("version", "2.0"), null)), null);
    }

    private static AgentModelResponse presentResponse() {
        String markdown = """
                # 需求产品文档：角色状态
                ## 1. 需求背景与目标
                背景说明。
                ## 2. 用户原始需求与澄清结论
                原始需求说明。
                ## 3. 功能范围与非目标
                范围说明。
                ## 4. 关键代码、API、平台版本和使用约束
                API 说明。
                ## 5. 历史背景与可复用方案
                历史说明。
                ## 6. 交互、数据和边界条件
                边界说明。
                ## 7. 实施步骤与影响范围
                步骤说明。
                ## 8. 验收标准
                验收说明。
                ## 9. wiki-Agent 来源列表
                来源说明。
                ## 10. 未验证假设、检索失败或缺失信息
                假设说明。
                """;
        ObjectNode arguments = JsonNodeFactory.instance.objectNode();
        arguments.put("markdown", markdown);
        arguments.putArray("sources").addObject()
                .put("docId", "doc-1")
                .put("filename", "doc-1.pdf")
                .put("versionNo", 2)
                .put("pageNo", 1)
                .put("snippet", "变量注册");
        arguments.putArray("assumptions");
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.PRESENT_PRODUCT_DOCUMENT,
                "present_product_document", arguments, null)), null);
    }

    private static AgentModelResponse tool(String name, JsonNode arguments) {
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.TOOL_CALL, name, arguments, null)), null);
    }

    private static AgentModelResponse askUser(String question) {
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.ASK_USER, "ask_user",
                JsonNodeFactory.instance.objectNode().put("question", question), question)), null);
    }

    private static AgentModelResponse finalResponse(String content) {
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.FINAL_RESPONSE,
                null, null, content)), null);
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
    static class ToolConfiguration {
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

        @Override
        public AgentModelResponse completeActions(AgentModelRequest request) {
            prompts.add(request.prompt());
            AgentModelResponse response = responses.poll();
            if (response == null) {
                throw new AssertionError("no scripted action response: " + request.prompt());
            }
            return response;
        }

        @Override
        public Completion complete(String prompt) {
            String content = prompt.contains("【工程上下文】") ? EDITOR_ANSWER : "{\"memories\":[]}";
            return new Completion(content, new Usage(1L, 1L, 2L, BigDecimal.ZERO));
        }
    }

    static class RecordingSink implements ResponseSink {
        private final List<String> names = new ArrayList<>();

        @Override
        public boolean emit(String eventName, Object payload) {
            names.add(eventName);
            return true;
        }
    }
}
