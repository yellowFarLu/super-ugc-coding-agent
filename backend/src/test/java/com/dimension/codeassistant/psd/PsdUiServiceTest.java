package com.dimension.codeassistant.psd;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.EditorBridgeException;
import com.dimension.codeassistant.context.model.CursorContext;
import com.dimension.codeassistant.context.model.InsertResult;
import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.RegisterResult;
import com.dimension.codeassistant.context.model.UiRegistration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PsdUiServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void generates_only_confirmed_layers_into_new_named_directory_with_type_overrides() throws IOException {
        Path psd = sample("confirmed.psd", List.of(
                new PsdFixtures.LayerSpec("button_ok", false),
                new PsdFixtures.LayerSpec("title_main", true)));
        PsdUiService service = service();

        PsdGenerateResult result = service.generate(
                psd, List.of(0), "assets/shop_ui", Map.of(0, "INPUT"));

        assertThat(result.slices()).hasSize(1);
        assertThat(result.slices().get(0).classification()).isEqualTo("INPUT");
        assertThat(result.slices().get(0).path()).startsWith("assets/shop_ui/");
        assertThat(tempDir.resolve("project").resolve(result.slices().get(0).path())).isRegularFile();
        assertThat(result.generatedCode()).contains("ac.createImage").doesNotContain("title_main");
    }

    @Test
    void registers_real_ui_and_assets_and_reports_registration_result() throws IOException {
        Path psd = sample("registered.psd", List.of(new PsdFixtures.LayerSpec("button_ok", true)));
        AtomicReference<UiRegistration> captured = new AtomicReference<>();
        EditorBridge online = onlineBridge(captured, null);
        PsdUiService service = new PsdUiService(new PsdPipeline(), online, tempDir.resolve("project").toString());

        PsdGenerateResult result = service.generate(psd, List.of(0), "assets/registered_ui", Map.of());

        assertThat(result.registered()).isTrue();
        assertThat(result.registrationError()).isNull();
        assertThat(result.uiName()).isEqualTo("registered_ui");
        assertThat(result.inserted()).isTrue();
        assertThat(result.generatedCode()).contains("inlayer: \"registered_ui\"");
        assertThat(captured.get()).isEqualTo(new UiRegistration("registered_ui", 8, 6, "assets/registered_ui",
                List.of(new UiRegistration.Asset("button_ok", result.slices().get(0).path()))));
    }

    @Test
    void registration_failure_is_reported_without_faking_registration_or_insert() throws IOException {
        Path psd = sample("duplicate-ui.psd", List.of(new PsdFixtures.LayerSpec("button_ok", true)));
        EditorBridge online = onlineBridge(new AtomicReference<>(),
                new EditorBridgeException("DUPLICATE_UI", "duplicate UI"));
        PsdUiService service = new PsdUiService(new PsdPipeline(), online, tempDir.resolve("project").toString());

        PsdGenerateResult result = service.generate(psd, List.of(0), "assets/duplicate_ui", Map.of());

        assertThat(result.registered()).isFalse();
        assertThat(result.registrationError()).contains("DUPLICATE_UI");
        assertThat(result.uiName()).isEqualTo("duplicate_ui");
        assertThat(result.inserted()).isTrue();
        assertThat(result.generatedCode()).contains("PSD 转 UI", "inlayer: \"duplicate_ui\"");
    }

    @Test
    void explicit_empty_selection_does_not_fall_back_to_all_layers() throws IOException {
        Path psd = sample("empty-selection.psd", List.of(new PsdFixtures.LayerSpec("button_ok", false)));
        PsdUiService service = service();

        PsdGenerateResult result = service.generate(psd, List.of(), "assets/empty_ui", Map.of());

        assertThat(result.slices()).isEmpty();
        assertThat(result.generatedCode()).contains("元素数: 0");
        assertThat(tempDir.resolve("project/assets/empty_ui")).doesNotExist();
    }

    @Test
    void rejects_an_existing_named_asset_directory() throws IOException {
        Path psd = sample("duplicate.psd", List.of(new PsdFixtures.LayerSpec("button_ok", false)));
        Files.createDirectories(tempDir.resolve("project/assets/shop_ui"));
        PsdUiService service = service();

        assertThatThrownBy(() -> service.generate(psd, List.of(0), "assets/shop_ui", Map.of()))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("already exists");
    }

    @Test
    void repeated_default_generation_cannot_overwrite_existing_slices() throws IOException {
        PsdUiService service = service();
        Path firstPsd = sample("first-default.psd", List.of(new PsdFixtures.LayerSpec("button_ok", false)));
        service.generate(firstPsd, List.of(0));
        Path exported = tempDir.resolve("project/assets/slice_0_button_ok.png");
        byte[] original = Files.readAllBytes(exported);
        Path secondPsd = sample("second-default.psd", List.of(
                new PsdFixtures.LayerSpec("button_ok", false, 128, true, "norm", 0, 0, null, List.of())));

        assertThatThrownBy(() -> service.generate(secondPsd, List.of(0)))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("already exists");
        assertThat(exported).hasBinaryContent(original);
    }

    @Test
    void failed_export_cleans_new_directory_so_same_name_can_be_retried() throws IOException {
        List<PsdFixtures.LayerSpec> layers = List.of(
                new PsdFixtures.LayerSpec("first", true), new PsdFixtures.LayerSpec("second", true));
        Path damaged = sample("damaged-export.psd", layers);
        byte[] bytes = Files.readAllBytes(damaged);
        PsdDocument document = PsdReader.read(bytes);
        RawLayer lastLayer = document.layers().get(document.layers().size() - 1);
        int channelLength = lastLayer.channels().get(lastLayer.channels().size() - 1).data().length;
        int lastChannelOffset = bytes.length - 8 * 6 * 3 - 2 - 4 - channelLength;
        bytes[lastChannelOffset] = 0;
        bytes[lastChannelOffset + 1] = 99;
        Files.write(damaged, bytes);
        assertThatThrownBy(() -> PsdDecoder.decode(PsdReader.read(bytes).layers().get(1)))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("unsupported psd channel compression");
        PsdUiService service = service();

        assertThatThrownBy(() -> service.generate(damaged, List.of(0, 1), "assets/retry_ui", Map.of()))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("unsupported psd channel compression");
        assertThat(tempDir.resolve("project/assets/retry_ui")).doesNotExist();

        Path valid = sample("valid-retry.psd", layers);
        PsdGenerateResult retried = service.generate(valid, List.of(0, 1), "assets/retry_ui", Map.of());
        assertThat(retried.slices()).hasSize(2);
    }

    @Test
    void rejects_asset_directories_outside_assets_or_with_unsafe_characters() throws IOException {
        Path psd = sample("unsafe-directory.psd", List.of(new PsdFixtures.LayerSpec("button_ok", false)));
        PsdUiService service = service();

        for (String directory : List.of("../outside", "assets/../outside", "assets/shop ui", "/tmp/assets")) {
            assertThatThrownBy(() -> service.generate(psd, List.of(0), directory, Map.of()))
                    .isInstanceOf(PsdParseException.class)
                    .hasMessageContaining("Invalid asset directory");
        }
    }

    @Test
    void rejects_unknown_layer_indices_and_unsupported_type_overrides() throws IOException {
        Path psd = sample("invalid-selection.psd", List.of(new PsdFixtures.LayerSpec("button_ok", false)));
        PsdUiService service = service();

        assertThatThrownBy(() -> service.generate(psd, List.of(9), "assets/invalid_index", Map.of()))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("Unknown layer index");
        assertThatThrownBy(() -> service.generate(psd, List.of(0), "assets/invalid_type", Map.of(0, "SCRIPT")))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("Unsupported layer type");
    }

    @Test
    void default_selection_excludes_background_hidden_and_group_layers() throws IOException {
        Path psd = sample("defaults.psd", List.of(
                new PsdFixtures.LayerSpec("background", false),
                new PsdFixtures.LayerSpec("hidden_button", false, 255, false, "norm", 0, 0, null, List.of()),
                new PsdFixtures.LayerSpec("visible_button", true)));
        PsdUiService service = service();

        PsdGenerateResult result = service.generate(psd, null, "assets/default_ui", Map.of());

        assertThat(result.slices()).extracting(PsdSlice::index).containsExactly(2);
    }

    private PsdUiService service() {
        EditorBridge offline = (EditorBridge) Proxy.newProxyInstance(
                EditorBridge.class.getClassLoader(), new Class<?>[]{EditorBridge.class},
                (proxy, method, args) -> {
                    throw new EditorBridgeException("EDITOR_OFFLINE", "offline");
                });
        return new PsdUiService(new PsdPipeline(), offline, tempDir.resolve("project").toString());
    }

    private EditorBridge onlineBridge(AtomicReference<UiRegistration> captured, EditorBridgeException registrationError) {
        return (EditorBridge) Proxy.newProxyInstance(
                EditorBridge.class.getClassLoader(), new Class<?>[]{EditorBridge.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "registerPsdUi" -> {
                        captured.set((UiRegistration) args[0]);
                        if (registrationError != null) {
                            throw registrationError;
                        }
                        yield new RegisterResult(true);
                    }
                    case "getCursorContext" -> new CursorContext("script.lua", new Position(0, 0));
                    case "insertAt" -> new InsertResult(true, new Position(1, 0));
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private Path sample(String name, List<PsdFixtures.LayerSpec> layers) throws IOException {
        Path file = tempDir.resolve(name);
        Files.write(file, PsdFixtures.writeRgb(8, 6, layers));
        return file;
    }
}
