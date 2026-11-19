package com.dimension.codeassistant.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.SymbolType;
import com.dimension.codeassistant.context.model.VariableSpec;
import com.dimension.codeassistant.context.ws.WebSocketEditorBridge;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 启动真实 editor-host（Node WebSocket 服务 + 本地项目文件）验证 bridge 契约。
 * 不使用任何内存假桥接。
 */
class WebSocketEditorBridgeIT {

    private static Process host;
    private static Path projectDir;
    private static WebSocketEditorBridge bridge;

    @BeforeAll
    static void startEditorHost() throws Exception {
        projectDir = Path.of("target", "editor-host-it-" + System.nanoTime()).toAbsolutePath();
        Files.createDirectories(projectDir);
        int port = freePort();
        Path editorHostDir = Path.of("..", "editor-host").toAbsolutePath().normalize();

        ProcessBuilder builder = new ProcessBuilder("node", "server.mjs")
                .directory(editorHostDir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.environment().put("EDITOR_PORT", Integer.toString(port));
        builder.environment().put("EDITOR_PROJECT_DIR", projectDir.toString());
        host = builder.start();
        host.getOutputStream().close();
        waitForPort(port);
        bridge = new WebSocketEditorBridge(new ObjectMapper(), "ws://127.0.0.1:" + port + "/editor");
    }

    @AfterAll
    static void stopEditorHost() throws IOException, InterruptedException {
        if (host != null) {
            host.destroy();
            host.waitFor(5, TimeUnit.SECONDS);
        }
    }

    @org.junit.jupiter.api.BeforeEach
    void resetProjectFiles() throws IOException {
        Files.writeString(projectDir.resolve("script.lua"), "", StandardCharsets.UTF_8);
        Files.writeString(projectDir.resolve("project.json"),
                "{\"variables\":[],\"functions\":[],\"assets\":[],\"ui\":[]}", StandardCharsets.UTF_8);
    }

    @Test
    void register_list_and_insert_round_trip_through_real_editor_host() throws IOException {
        assertThat(bridge.registerVariable(new VariableSpec("hp", "number", "100")).registered()).isTrue();

        List<ProjectSymbol> symbols = bridge.listProjectSymbols();
        assertThat(symbols).anyMatch(s -> s.type() == SymbolType.VARIABLE && s.name().equals("hp"));

        var result = bridge.insertAt(new Position(0, 0), "local hp = 100\n");
        assertThat(result.applied()).isTrue();
        assertThat(result.newPosition()).isEqualTo(new Position(1, 0));

        String saved = Files.readString(projectDir.resolve("script.lua"), StandardCharsets.UTF_8);
        assertThat(saved).startsWith("local hp = 100");
        assertThat(bridge.getDocument()).isEqualTo(saved);
    }

    @Test
    void duplicate_variable_is_rejected_by_host() {
        bridge.registerVariable(new VariableSpec("atk", "number", "1"));
        assertThatThrownBy(() -> bridge.registerVariable(new VariableSpec("atk", "number", "2")))
                .isInstanceOf(EditorBridgeException.class)
                .hasMessageContaining("DUPLICATE_VARIABLE");
    }

    @Test
    void replace_range_edits_real_file() throws IOException {
        bridge.insertAt(new Position(0, 0), "local a = 1\n");
        var result = bridge.replaceRange(new Position(0, 0), new Position(1, 0), "local a = 2\n");

        assertThat(result.applied()).isTrue();
        assertThat(Files.readString(projectDir.resolve("script.lua"), StandardCharsets.UTF_8))
                .startsWith("local a = 2");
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
