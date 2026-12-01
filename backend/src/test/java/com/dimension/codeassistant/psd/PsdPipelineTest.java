package com.dimension.codeassistant.psd;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PsdPipelineTest {

    @TempDir
    Path tempDir;

    private final PsdPipeline pipeline = new PsdPipeline();

    private Path sample(int width, int height, int layers) throws IOException {
        List<PsdFixtures.LayerSpec> specs = new java.util.ArrayList<>();
        for (int i = 0; i < layers; i++) {
            specs.add(new PsdFixtures.LayerSpec("图层" + i, i % 2 == 0));
        }
        Path file = tempDir.resolve("sample-" + width + "x" + height + "-" + layers + ".psd");
        Files.write(file, PsdFixtures.writeRgb(width, height, specs));
        return file;
    }

    @Test
    void parses_layers_with_bounded_threads() throws IOException {
        Path file = sample(32, 32, 3);

        PsdResult result = pipeline.parse(file, new PsdParseOptions(2, 200, 1_000_000L, 30_000L));

        assertThat(result.layerCount()).isEqualTo(3);
        assertThat(result.layers()).hasSize(3);
        assertThat(result.degraded()).isFalse();
        assertThat(result.parallelism()).isLessThanOrEqualTo(2);
        assertThat(result.layers()).allMatch(PsdLayerResult::decoded);
        assertThat(result.layers().get(0).decodedBytes()).isEqualTo(3L * 32 * 32);
        assertThat(result.layers()).extracting(PsdLayerResult::classification)
                .allMatch(value -> value.equals("IMAGE"));
    }

    @Test
    void preserves_all_layer_metadata_when_decode_limit_is_exceeded() throws IOException {
        Path file = sample(16, 16, 3);

        PsdResult result = pipeline.parse(file, new PsdParseOptions(4, 1, 1_000_000L, 30_000L));

        assertThat(result.degraded()).isTrue();
        assertThat(result.degradedReason()).contains("layer limit");
        assertThat(result.layers()).hasSize(3);
        assertThat(result.layers()).filteredOn(PsdLayerResult::decoded).hasSize(1);
        assertThat(result.layerCount()).isEqualTo(3);
    }

    @Test
    void preserves_group_layers_without_exposing_bounding_sentinel() throws IOException {
        List<PsdFixtures.LayerSpec> specs = List.of(
                new PsdFixtures.LayerSpec("group bounds", false, 255, true, "norm", 0, 3, null, List.of()),
                new PsdFixtures.LayerSpec("child", false),
                new PsdFixtures.LayerSpec("menu group", false, 200, true, "norm", 0, 1, null, List.of()),
                new PsdFixtures.LayerSpec("top", false));
        Path file = tempDir.resolve("groups.psd");
        Files.write(file, PsdFixtures.writeRgb(8, 6, specs));

        PsdResult result = pipeline.parse(file, PsdParseOptions.DEFAULT);

        assertThat(result.layerCount()).isEqualTo(3);
        assertThat(result.layers()).extracting(PsdLayerResult::name)
                .containsExactly("child", "menu group", "top");
    }

    @Test
    void reads_layer_tree_properties_and_additional_features() throws IOException {
        byte[] mask = new byte[20];
        List<PsdFixtures.LayerSpec> specs = List.of(
                new PsdFixtures.LayerSpec("group bounds", false, 255, true, "norm", 0, 3, null, List.of()),
                new PsdFixtures.LayerSpec("child", false, 128, false, "mul ", 1, 0, mask,
                        List.of(new PsdFixtures.AdditionalBlock("SoLd", new byte[]{1, 2, 3}))),
                new PsdFixtures.LayerSpec("menu group", false, 200, true, "norm", 0, 1, null, List.of()),
                new PsdFixtures.LayerSpec("top", false));
        Path file = tempDir.resolve("layer-properties.psd");
        Files.write(file, PsdFixtures.writeRgb(8, 6, specs));

        PsdResult result = pipeline.parse(file, PsdParseOptions.DEFAULT);

        PsdLayerResult child = result.layers().get(0);
        assertThat(child.index()).isEqualTo(1);
        assertThat(child.parentIndex()).isEqualTo(2);
        assertThat(child.depth()).isEqualTo(1);
        assertThat(child.kind()).isEqualTo("SMART_OBJECT");
        assertThat(child.visible()).isFalse();
        assertThat(child.opacity()).isEqualTo(128);
        assertThat(child.blendMode()).isEqualTo("mul ");
        assertThat(child.clipping()).isTrue();
        assertThat(child.hasMask()).isTrue();
        assertThat(child.additionalKeys()).contains("SoLd");
        PsdLayerResult group = result.layers().get(1);
        assertThat(group.kind()).isEqualTo("GROUP");
        assertThat(group.parentIndex()).isNull();
        assertThat(group.depth()).isZero();
        assertThat(group.opacity()).isEqualTo(200);
    }

    @Test
    void reads_actual_text_content_font_and_transform() throws IOException {
        PsdFixtures.LayerSpec text = new PsdFixtures.LayerSpec(
                "misleading layer name", false, 255, true, "norm", 0, 0, null,
                List.of(new PsdFixtures.AdditionalBlock(
                        "TySh", PsdFixtures.textBlock("游戏商城", "AdobeHeitiStd-Regular", 36, 1194.25, 106.5))));
        Path file = tempDir.resolve("text.psd");
        Files.write(file, PsdFixtures.writeRgb(8, 6, List.of(text)));

        PsdLayerResult result = pipeline.parse(file, PsdParseOptions.DEFAULT).layers().get(0);

        assertThat(result.kind()).isEqualTo("TEXT");
        assertThat(result.text()).isEqualTo("游戏商城");
        assertThat(result.fontNames()).containsExactly("AdobeHeitiStd-Regular");
        assertThat(result.fontSize()).isEqualTo(36);
        assertThat(result.transform()).containsExactly(1.0, 0.0, 0.0, 1.0, 1194.25, 106.5);
    }

    @Test
    void marks_unrendered_layer_effects_as_explicit_degradation_while_keeping_base_pixels() throws IOException {
        PsdFixtures.LayerSpec withEffects = new PsdFixtures.LayerSpec(
                "shadow button", false, 255, true, "norm", 0, 0, null,
                List.of(new PsdFixtures.AdditionalBlock("lfx2", new byte[]{0, 0, 0, 0})));
        Path file = tempDir.resolve("layer-effects.psd");
        Files.write(file, PsdFixtures.writeRgb(8, 6, List.of(withEffects)));

        PsdResult result = pipeline.parse(file, PsdParseOptions.DEFAULT);

        assertThat(result.degraded()).isTrue();
        assertThat(result.degradedReason()).contains("layer effects");
        assertThat(result.layers().get(0).decoded()).isTrue();
        assertThat(result.layers().get(0).parseWarnings())
                .anyMatch(warning -> warning.contains("layer effects") && warning.contains("lfx2"));
    }

    @Test
    void keeps_effects_warning_when_another_degradation_already_exists() throws IOException {
        PsdFixtures.LayerSpec withEffects = new PsdFixtures.LayerSpec(
                "shadow button", false, 255, true, "norm", 0, 0, null,
                List.of(new PsdFixtures.AdditionalBlock("lfx2", new byte[]{0, 0, 0, 0})));
        Path file = tempDir.resolve("effects-and-layer-limit.psd");
        Files.write(file, PsdFixtures.writeRgb(8, 6, List.of(withEffects, new PsdFixtures.LayerSpec("other", false))));

        PsdResult result = pipeline.parse(file, new PsdParseOptions(2, 1, 1_000_000L, 30_000L));

        assertThat(result.degraded()).isTrue();
        assertThat(result.degradedReason()).contains("layer limit", "layer effects");
    }

    @Test
    void degrades_oversized_layer_even_when_document_dimensions_are_small() throws IOException {
        Path file = sample(8, 6, 1);
        byte[] bytes = Files.readAllBytes(file);
        ByteBuffer.wrap(bytes).putInt(52, 1000).putInt(56, 1000);
        Files.write(file, bytes);

        PsdResult result = pipeline.parse(file, new PsdParseOptions(2, 200, 100L, 30_000L));

        assertThat(result.degraded()).isTrue();
        assertThat(result.degradedReason()).contains("layer pixel limit");
        assertThat(result.layers().get(0).decoded()).isFalse();
        assertThat(result.layers().get(0).decodedBytes()).isZero();
    }

    @Test
    void enforces_decoded_byte_budget_across_parallel_layers() throws IOException {
        Path file = sample(8, 6, 2);

        PsdResult result = pipeline.parse(file, new PsdParseOptions(2, 200, 1_000_000L, 200L, 30_000L));

        assertThat(result.degraded()).isTrue();
        assertThat(result.degradedReason()).contains("decoded byte limit", "layer 1");
        assertThat(result.layers().get(0).decoded()).isTrue();
        assertThat(result.layers().get(0).decodedBytes()).isEqualTo(144L);
        assertThat(result.layers().get(1).decoded()).isFalse();
        assertThat(result.layers().get(1).decodedBytes()).isZero();
    }

    @Test
    void degrades_to_metadata_when_pixel_limit_exceeded() throws IOException {
        Path file = sample(32, 32, 3);

        PsdResult result = pipeline.parse(file, new PsdParseOptions(4, 200, 100L, 30_000L));

        assertThat(result.degraded()).isTrue();
        assertThat(result.degradedReason()).contains("pixel limit");
        assertThat(result.layers()).hasSize(3);
        assertThat(result.layers()).noneMatch(PsdLayerResult::decoded);
        assertThat(result.layers()).allMatch(layer -> layer.decodedBytes() == 0L);
    }
}
