package com.dimension.codeassistant.apply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.dimension.codeassistant.apply.model.ApplyPatchRequest;
import com.dimension.codeassistant.apply.model.ApplyPatchResult;
import com.dimension.codeassistant.apply.model.CodePatch;
import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.EditorBridgeException;
import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.SymbolType;
import com.dimension.codeassistant.context.model.VariableSpec;
import com.dimension.codeassistant.observability.EventRepository;
import com.dimension.codeassistant.observability.TraceEvent;
import com.dimension.codeassistant.snapshot.SnapshotRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 真实 editor-host + 真实 MySQL 验证写链路：权限门、冲突阻断、写后补偿与 ApplyRecord。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
@AutoConfigureMockMvc
class ApplyPatchToolIT {

    private static final String PROJECT_ID = "apply-tool-it";
    private static final Process HOST;
    private static final Path PROJECT_DIR;
    private static final int PORT;

    static {
        try {
            PROJECT_DIR = Path.of("target", "apply-tool-it-" + System.nanoTime()).toAbsolutePath();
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
    private ApplyPatchTool applyPatchTool;

    @Autowired
    private ApplyRecordRepository applyRecords;

    @Autowired
    private SnapshotRepository snapshots;

    @Autowired
    private EditorBridge editorBridge;

    @Autowired
    private EventRepository events;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void reset() throws IOException {
        applyRecords.deleteAll();
        snapshots.deleteAll();
        Files.writeString(PROJECT_DIR.resolve("script.lua"), "", StandardCharsets.UTF_8);
        Files.writeString(PROJECT_DIR.resolve("project.json"),
                "{\"variables\":[],\"functions\":[],\"assets\":[],\"ui\":[]}", StandardCharsets.UTF_8);
    }

    @Test
    void conflict_blocks_write_and_records_nothing() throws IOException {
        Files.writeString(PROJECT_DIR.resolve("project.json"), """
                {"variables":[{"name":"hp","type":"number","initialValue":100}],
                 "functions":[],"assets":[],"ui":[]}
                """, StandardCharsets.UTF_8);

        CodePatch patch = patch("local hp = 200\n", List.of(new VariableSpec("hp", "number", "200")));

        assertThatThrownBy(() -> applyPatchTool.apply(request(patch, true)))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("DUPLICATE_VARIABLE");

        assertThat(applyRecords.count()).isZero();
        assertThat(editorBridge.getDocument()).isEmpty();
    }

    @Test
    void unconfirmed_write_is_blocked_before_any_change() {
        CodePatch patch = patch("local atk = 10\n", List.of(new VariableSpec("atk", "number", "10")));

        assertThatThrownBy(() -> applyPatchTool.apply(request(patch, false)))
                .isInstanceOf(ConfirmationRequiredException.class);

        assertThat(applyRecords.count()).isZero();
        assertThat(editorBridge.getDocument()).isEmpty();
    }

    @Test
    void confirmed_write_inserts_registers_snapshots_and_records_applied() {
        String code = "local atk = 10\n";
        CodePatch patch = patch(code, List.of(new VariableSpec("atk", "number", "10")));

        ApplyPatchResult result = applyPatchTool.apply(request(patch, true));

        assertThat(result.applied()).isTrue();
        assertThat(result.snapshotId()).isNotBlank();
        assertThat(result.applyRecordId()).isNotBlank();
        assertThat(applyRecords.statusOf(result.applyRecordId())).isEqualTo("APPLIED");
        assertThat(editorBridge.getDocument()).isEqualTo(code);
        assertThat(editorBridge.listProjectSymbols())
                .anyMatch(s -> s.type() == SymbolType.VARIABLE && s.name().equals("atk"));
        assertThat(snapshots.list(PROJECT_ID)).hasSize(1);
        assertThat(snapshots.list(PROJECT_ID).get(0).afterCode()).isEqualTo(code);
    }

    @Test
    void failed_registration_compensates_document_and_records_failed() {
        CodePatch patch = patch("local bad-name = 1\n", List.of(new VariableSpec("bad-name", "number", "1")));

        assertThatThrownBy(() -> applyPatchTool.apply(request(patch, true)))
                .isInstanceOf(EditorBridgeException.class)
                .hasMessageContaining("INVALID_VARIABLE_NAME");

        assertThat(editorBridge.getDocument()).isEmpty();
        assertThat(applyRecords.count()).isEqualTo(1);
        assertThat(applyRecords.latestStatus()).isEqualTo("FAILED");
        assertThat(snapshots.list(PROJECT_ID)).isEmpty();
        assertThat(editorBridge.listProjectSymbols())
                .noneMatch(s -> s.name().equals("bad-name"));
    }

    @Test
    void successful_apply_emits_adopt_event_under_request_trace() throws Exception {
        String traceId = "trace-adopt-" + UUID.randomUUID();
        String body = objectMapper.writeValueAsString(Map.of(
                "userId", "u1",
                "sessionId", "session-adopt",
                "turnId", "turn-adopt",
                "patch", Map.of(
                        "targetFile", "script.lua",
                        "start", Map.of("line", 0, "character", 0),
                        "end", Map.of("line", 0, "character", 0),
                        "oldCode", "",
                        "newCode", "local adoptHp = 1\n",
                        "declaredVariables", List.of(
                                Map.of("name", "adoptHp", "type", "number", "initialValue", "1")),
                        "referencedSymbols", List.of()),
                "confirmed", true));

        mockMvc.perform(post("/assistant/apply")
                        .header("X-Trace-Id", traceId)
                        .header("X-Session-Id", "session-adopt")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());

        List<TraceEvent> recorded = awaitEvents(traceId);
        assertThat(recorded)
                .anyMatch(event -> "ADOPT".equals(event.stage()) && "apply_patch".equals(event.method()));
    }

    @Test
    void insert_at_midfile_position_lands_between_lines() throws IOException {
        Files.writeString(PROJECT_DIR.resolve("script.lua"), "line0\nline1\nline2\n", StandardCharsets.UTF_8);

        CodePatch patch = patchAt("script.lua", new Position(1, 0), new Position(1, 0), "", "INSERTED\n");

        ApplyPatchResult result = applyPatchTool.apply(request(patch, true));

        assertThat(result.applied()).isTrue();
        assertThat(editorBridge.getDocument()).isEqualTo("line0\nINSERTED\nline1\nline2\n");
    }

    @Test
    void replace_range_replaces_exactly_selected_range() throws IOException {
        Files.writeString(PROJECT_DIR.resolve("script.lua"), "aaa\nbbb\nccc\n", StandardCharsets.UTF_8);

        CodePatch patch = patchAt("script.lua", new Position(1, 0), new Position(1, 3), "bbb", "XXX");

        ApplyPatchResult result = applyPatchTool.apply(request(patch, true));

        assertThat(result.applied()).isTrue();
        assertThat(editorBridge.getDocument()).isEqualTo("aaa\nXXX\nccc\n");
    }

    private CodePatch patchAt(String file, Position start, Position end, String oldCode, String newCode) {
        return new CodePatch(file, start, end, oldCode, newCode, List.of(), List.of());
    }

    private List<TraceEvent> awaitEvents(String traceId) throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            List<TraceEvent> recorded = events.findByTraceId(traceId);
            if (!recorded.isEmpty()) {
                return recorded;
            }
            Thread.sleep(100);
        }
        return List.of();
    }

    private ApplyPatchRequest request(CodePatch patch, boolean confirmed) {
        return new ApplyPatchRequest("u1", "session-1", "turn-1", patch, confirmed);
    }

    private CodePatch patch(String newCode, List<VariableSpec> variables) {
        return new CodePatch("script.lua", new Position(0, 0), new Position(0, 0),
                "", newCode, variables, List.of());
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
}
