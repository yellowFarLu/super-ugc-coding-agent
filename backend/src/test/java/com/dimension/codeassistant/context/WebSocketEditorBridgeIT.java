package com.dimension.codeassistant.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.SymbolType;
import com.dimension.codeassistant.context.model.UiRegistration;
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
    private static String editorUrl;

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
        editorUrl = "ws://127.0.0.1:" + port + "/editor";
        bridge = new WebSocketEditorBridge(new ObjectMapper(), editorUrl);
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
    void register_psd_ui_atomically_registers_ui_and_assets_in_real_project() throws IOException {
        Files.createDirectories(projectDir.resolve("assets/shop_ui"));
        Files.write(projectDir.resolve("assets/shop_ui/button_ok.png"), new byte[]{1});
        UiRegistration registration = new UiRegistration("shop_ui", 1890, 1417, "assets/shop_ui",
                List.of(new UiRegistration.Asset("button_ok", "assets/shop_ui/button_ok.png")));

        assertThat(bridge.registerPsdUi(registration).registered()).isTrue();

        var project = new ObjectMapper().readTree(Files.readString(projectDir.resolve("project.json")));
        assertThat(project.path("ui")).anySatisfy(ui -> {
            assertThat(ui.path("name").asText()).isEqualTo("shop_ui");
            assertThat(ui.path("resId").asText()).isEqualTo("shop_ui");
            assertThat(ui.path("width").asInt()).isEqualTo(1890);
            assertThat(ui.path("height").asInt()).isEqualTo(1417);
        });
        assertThat(project.path("assets")).anySatisfy(asset -> {
            assertThat(asset.path("name").asText()).isEqualTo("button_ok");
            assertThat(asset.path("path").asText()).isEqualTo("assets/shop_ui/button_ok.png");
        });
        assertThat(bridge.listProjectSymbols()).anyMatch(
                symbol -> symbol.type() == SymbolType.UI && symbol.name().equals("shop_ui"));
    }

    @Test
    void duplicate_psd_ui_is_rejected_without_partially_adding_assets() throws IOException {
        Files.createDirectories(projectDir.resolve("assets/shop_ui"));
        Files.write(projectDir.resolve("assets/shop_ui/first.png"), new byte[]{1});
        Files.createDirectories(projectDir.resolve("assets/other_ui"));
        Files.write(projectDir.resolve("assets/other_ui/second.png"), new byte[]{2});
        bridge.registerPsdUi(new UiRegistration("shop_ui", 100, 80, "assets/shop_ui",
                List.of(new UiRegistration.Asset("first", "assets/shop_ui/first.png"))));

        assertThatThrownBy(() -> bridge.registerPsdUi(new UiRegistration("shop_ui", 100, 80, "assets/other_ui",
                List.of(new UiRegistration.Asset("second", "assets/other_ui/second.png")))))
                .isInstanceOf(EditorBridgeException.class)
                .hasMessageContaining("DUPLICATE_UI");

        var project = new ObjectMapper().readTree(Files.readString(projectDir.resolve("project.json")));
        assertThat(project.path("ui")).hasSize(1);
        assertThat(project.path("assets")).hasSize(1);
        assertThat(project.path("assets").get(0).path("name").asText()).isEqualTo("first");
    }

    @Test
    void project_write_replaces_stale_temporary_file_without_leaving_partial_json() throws IOException {
        Path temporary = projectDir.resolve("project.json.tmp");
        Files.writeString(temporary, "{truncated", StandardCharsets.UTF_8);
        Files.createDirectories(projectDir.resolve("assets/atomic_ui"));
        Files.write(projectDir.resolve("assets/atomic_ui/layer.png"), new byte[]{1});

        bridge.registerPsdUi(new UiRegistration("atomic_ui", 100, 80, "assets/atomic_ui",
                List.of(new UiRegistration.Asset("layer", "assets/atomic_ui/layer.png"))));

        assertThat(temporary).doesNotExist();
        var project = new ObjectMapper().readTree(Files.readString(projectDir.resolve("project.json")));
        assertThat(project.path("ui").get(0).path("name").asText()).isEqualTo("atomic_ui");
    }

    @Test
    void rejects_missing_psd_asset_without_registering_ui() throws IOException {
        UiRegistration registration = new UiRegistration("missing_png", 100, 80, "assets/missing_png",
                List.of(new UiRegistration.Asset("layer", "assets/missing_png/layer.png")));

        assertThatThrownBy(() -> bridge.registerPsdUi(registration))
                .isInstanceOf(EditorBridgeException.class)
                .hasMessageContaining("INVALID_UI_ASSET");

        var project = new ObjectMapper().readTree(Files.readString(projectDir.resolve("project.json")));
        assertThat(project.path("ui")).isEmpty();
        assertThat(project.path("assets")).isEmpty();
    }

    @Test
    void rejects_malformed_psd_ui_registration_contract() throws Exception {
        assertThat(rawPsdRegistration("{\"name\":\"bad_dir\",\"width\":100,\"height\":80,"
                + "\"assetDirectory\":\"../../outside\",\"assets\":[]}"))
                .contains("INVALID_UI_DIRECTORY");
        assertThat(rawPsdRegistration("{\"name\":\"bad_assets\",\"width\":100,\"height\":80,"
                + "\"assetDirectory\":\"assets/bad_assets\",\"assets\":{}}"))
                .contains("INVALID_UI_ASSET");
        assertThat(rawPsdRegistration("{\"name\":\"bad_name\",\"width\":100,\"height\":80,"
                + "\"assetDirectory\":\"assets/bad_name\",\"assets\":[{\"name\":{},"
                + "\"path\":\"assets/bad_name/layer.png\"}]}"))
                .contains("INVALID_UI_ASSET");
    }

    @Test
    void replace_range_edits_real_file() throws IOException {
        bridge.insertAt(new Position(0, 0), "local a = 1\n");
        var result = bridge.replaceRange(new Position(0, 0), new Position(1, 0), "local a = 2\n");

        assertThat(result.applied()).isTrue();
        assertThat(Files.readString(projectDir.resolve("script.lua"), StandardCharsets.UTF_8))
                .startsWith("local a = 2");
    }

    private String rawPsdRegistration(String payload) throws Exception {
        CompletableFuture<String> response = new CompletableFuture<>();
        WebSocket.Listener listener = new WebSocket.Listener() {
            @Override
            public java.util.concurrent.CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                if (last) {
                    response.complete(data.toString());
                }
                webSocket.request(1);
                return null;
            }
        };
        WebSocket socket = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create(editorUrl), listener).join();
        try {
            socket.sendText("{\"id\":\"raw\",\"op\":\"registerPsdUi\",\"payload\":" + payload + "}", true).join();
            return response.get(5, TimeUnit.SECONDS);
        } finally {
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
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
}
