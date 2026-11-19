package com.dimension.codeassistant.psd;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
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
    void degrades_when_layer_limit_exceeded() throws IOException {
        Path file = sample(16, 16, 3);

        PsdResult result = pipeline.parse(file, new PsdParseOptions(4, 1, 1_000_000L, 30_000L));

        assertThat(result.degraded()).isTrue();
        assertThat(result.degradedReason()).contains("layer limit");
        assertThat(result.layers()).hasSize(1);
        assertThat(result.layerCount()).isEqualTo(3);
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
