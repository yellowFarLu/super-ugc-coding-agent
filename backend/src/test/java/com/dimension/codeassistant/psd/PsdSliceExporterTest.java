package com.dimension.codeassistant.psd;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PsdSliceExporterTest {

    @TempDir
    Path tempDir;

    private final PsdPipeline pipeline = new PsdPipeline();

    private Path sample() throws IOException {
        List<PsdFixtures.LayerSpec> specs = List.of(
                new PsdFixtures.LayerSpec("button_ok", false),
                new PsdFixtures.LayerSpec("title_main", true));
        Path file = tempDir.resolve("ui.psd");
        Files.write(file, PsdFixtures.writeRgb(8, 6, specs));
        return file;
    }

    @Test
    void exports_all_layers_as_png_when_no_selection() throws IOException {
        Path file = sample();
        Path out = tempDir.resolve("assets");

        List<PsdSlice> slices = PsdSliceExporter.export(file, Set.of(), out);

        assertThat(slices).hasSize(2);
        for (PsdSlice slice : slices) {
            assertThat(slice.path()).startsWith("assets/slice_").endsWith(".png");
            assertThat(slice.width()).isEqualTo(8);
            assertThat(slice.height()).isEqualTo(6);
            assertThat(slice.bytes()).isGreaterThan(0L);
            assertThat(Files.exists(out.resolve(slice.path().replace("assets/", "")))).isTrue();
        }
    }

    @Test
    void exports_only_selected_layers() throws IOException {
        Path file = sample();

        List<PsdSlice> slices = PsdSliceExporter.export(file, Set.of(0), tempDir.resolve("assets"));

        assertThat(slices).hasSize(1);
        assertThat(slices.get(0).index()).isEqualTo(0);
    }

    @Test
    void exports_into_named_directory_and_applies_type_overrides() throws IOException {
        Path file = sample();
        Path out = tempDir.resolve("assets").resolve("shop_ui");

        List<PsdSlice> slices = PsdSliceExporter.export(
                file, Set.of(), out, "assets/shop_ui", java.util.Map.of(0, "BUTTON", 1, "INPUT"));

        assertThat(slices).extracting(PsdSlice::classification).containsExactly("BUTTON", "INPUT");
        assertThat(slices).allMatch(slice -> slice.path().startsWith("assets/shop_ui/"));
        assertThat(slices).allMatch(slice -> Files.exists(out.resolve(slice.path().replace("assets/shop_ui/", ""))));
    }

    @Test
    void export_applies_layer_opacity_to_alpha() throws IOException {
        Path file = tempDir.resolve("opacity.psd");
        Files.write(file, PsdFixtures.writeRgb(8, 6, List.of(
                new PsdFixtures.LayerSpec("half transparent", false, 128, true, "norm", 0, 0, null, List.of()))));
        Path out = tempDir.resolve("assets");

        List<PsdSlice> slices = PsdSliceExporter.export(file, Set.of(), out);

        int argb = javax.imageio.ImageIO.read(out.resolve(slices.get(0).path().replace("assets/", "")).toFile())
                .getRGB(0, 0);
        assertThat(argb >>> 24).isEqualTo(128);
    }

    @Test
    void export_applies_user_mask_channel_to_alpha() throws IOException {
        Path file = tempDir.resolve("mask.psd");
        Files.write(file, PsdFixtures.writeRgb(8, 6, List.of(
                new PsdFixtures.LayerSpec("masked", false, 255, true, "norm", 0, 0, new byte[20], List.of()))));
        Path out = tempDir.resolve("assets");

        List<PsdSlice> slices = PsdSliceExporter.export(file, Set.of(), out);

        int argb = javax.imageio.ImageIO.read(out.resolve(slices.get(0).path().replace("assets/", "")).toFile())
                .getRGB(0, 0);
        assertThat(argb >>> 24).isEqualTo(128);
    }

    @Test
    void reads_standard_unicode_layer_names_for_classification() throws IOException {
        Path file = tempDir.resolve("unicode.psd");
        Files.write(file, PsdFixtures.writeRgbWithUnicodeNames(8, 6, List.of(
                new PsdFixtures.LayerSpec("开始游戏", false),
                new PsdFixtures.LayerSpec("标题", false))));

        PsdResult result = pipeline.parse(file, PsdParseOptions.DEFAULT);

        assertThat(result.layers()).extracting(PsdLayerResult::name)
                .containsExactly("开始游戏", "标题");
        assertThat(result.layers()).extracting(PsdLayerResult::classification)
                .containsExactly("BUTTON", "TEXT");
    }

    @Test
    void generator_emits_real_avg_api_calls_referencing_assets() throws IOException {
        Path file = sample();
        PsdResult result = pipeline.parse(file, PsdParseOptions.DEFAULT);
        List<PsdSlice> slices = PsdSliceExporter.export(file, Set.of(), tempDir.resolve("assets"));

        String code = PsdUiGenerator.generate(result, slices);

        assertThat(code).contains("await ac.createImage", "await ac.createOption", "resId", "nResId", "sResId");
        assertThat(code).doesNotContain("TODO", "print(", "renderPsdUI");
        assertThat(slices).allMatch(s -> code.contains(s.path()));
    }
}
