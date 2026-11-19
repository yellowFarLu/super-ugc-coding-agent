package com.dimension.codeassistant.template;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.dimension.codeassistant.apply.ApplyRecordRepository;
import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.snapshot.SnapshotRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 真实 editor-host + 真实 MySQL 验证模板装配复用写链路：缺参阻断、默认值回退、快照与记录。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class TemplateAssemblerIT {

    private static final String PROJECT_ID = "template-assembler-it";
    private static final Process HOST;
    private static final Path PROJECT_DIR;
    private static final int PORT;

    static {
        try {
            PROJECT_DIR = Path.of("target", "template-assembler-it-" + System.nanoTime()).toAbsolutePath();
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
    private TemplateAssembler assembler;

    @Autowired
    private ApplyRecordRepository applyRecords;

    @Autowired
    private SnapshotRepository snapshots;

    @Autowired
    private EditorBridge editorBridge;

    @BeforeEach
    void reset() throws IOException {
        applyRecords.deleteAll();
        snapshots.deleteAll();
        Files.writeString(PROJECT_DIR.resolve("script.lua"), "", StandardCharsets.UTF_8);
        Files.writeString(PROJECT_DIR.resolve("project.json"),
                "{\"variables\":[],\"functions\":[],\"assets\":[],\"ui\":[]}", StandardCharsets.UTF_8);
    }

    @Test
    void missing_required_param_blocks_any_write() {
        AssembleRequest request = new AssembleRequest("u1", "s1", "t1", "dialogue_node",
                Map.of("nodeVar", "dialogNode"), true);

        assertThatThrownBy(() -> assembler.assemble(request))
                .isInstanceOf(TemplateParamException.class)
                .satisfies(ex -> assertThat(((TemplateParamException) ex).missing())
                        .containsExactly("speaker", "text"));

        assertThat(editorBridge.getDocument()).isEmpty();
        assertThat(applyRecords.count()).isZero();
        assertThat(snapshots.list(PROJECT_ID)).isEmpty();
    }

    @Test
    void omitted_default_is_applied_with_warning_and_write_chain_records_snapshot() {
        AssembleRequest request = new AssembleRequest("u1", "s1", "t1", "character_status",
                Map.of("varName", "tplHp"), true);

        AssembleResult result = assembler.assemble(request);

        assertThat(result.applied()).isTrue();
        assertThat(result.renderedCode()).isEqualTo("local tplHp = 100\n");
        assertThat(result.warnings()).anyMatch(w -> w.contains("initialValue"));
        assertThat(editorBridge.getDocument()).isEqualTo("local tplHp = 100\n");
        assertThat(snapshots.list(PROJECT_ID)).hasSize(1);
        assertThat(applyRecords.statusOf(result.applyRecordId())).isEqualTo("APPLIED");
        assertThat(editorBridge.listProjectSymbols())
                .extracting(ProjectSymbol::name)
                .contains("tplHp");
    }

    @Test
    void unconfirmed_assembly_is_blocked_before_write() {
        AssembleRequest request = new AssembleRequest("u1", "s1", "t1", "character_status",
                Map.of("varName", "tplAtk"), false);

        assertThatThrownBy(() -> assembler.assemble(request))
                .isInstanceOf(com.dimension.codeassistant.apply.ConfirmationRequiredException.class);

        assertThat(editorBridge.getDocument()).isEmpty();
        assertThat(applyRecords.count()).isZero();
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
