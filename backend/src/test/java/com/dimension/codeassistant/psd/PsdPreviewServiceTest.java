package com.dimension.codeassistant.psd;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PsdPreviewServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void creates_real_preview_file_for_every_nonempty_layer() throws Exception {
        Path psd = tempDir.resolve("preview.psd");
        Files.write(psd, PsdFixtures.writeRgb(8, 6, List.of(
                new PsdFixtures.LayerSpec("background", false),
                new PsdFixtures.LayerSpec("button_ok", false))));
        PsdResult parsed = new PsdPipeline().parse(psd, PsdParseOptions.DEFAULT);
        PsdPreviewService service = new PsdPreviewService(tempDir.resolve("previews").toString());

        PsdPreviewService.PreviewBatch batch = service.create(psd, parsed);

        assertThat(batch.previews()).hasSize(2);
        assertThat(batch.previews()).extracting(PsdResult.Preview::index).containsExactly(0, 1);
        for (PsdResult.Preview preview : batch.previews()) {
            assertThat(preview.url()).isEqualTo("/api/psd/previews/" + batch.documentId() + "/" + preview.index());
            assertThat(Files.size(service.previewPath(batch.documentId(), preview.index()))).isGreaterThan(0);
        }
    }

    @Test
    void skips_previews_for_layers_excluded_by_request_decoded_byte_budget() throws Exception {
        Path psd = tempDir.resolve("request-budget.psd");
        Files.write(psd, PsdFixtures.writeRgb(8, 6, List.of(
                new PsdFixtures.LayerSpec("first", false),
                new PsdFixtures.LayerSpec("second", false))));
        PsdResult parsed = new PsdPipeline().parse(
                psd, new PsdParseOptions(2, 200, 1_000_000L, 200L, 30_000L));
        PsdPreviewService service = new PsdPreviewService(tempDir.resolve("previews").toString());

        PsdPreviewService.PreviewBatch batch = service.create(psd, parsed);

        assertThat(batch.previews()).extracting(PsdResult.Preview::index).containsExactly(0);
        assertThat(service.previewPath(batch.documentId(), 0)).isRegularFile();
    }

    @Test
    void returns_no_previews_when_decoded_byte_budget_excludes_every_layer() throws Exception {
        Path psd = tempDir.resolve("layer-budget.psd");
        Files.write(psd, PsdFixtures.writeRgb(8, 6,
                List.of(new PsdFixtures.LayerSpec("oversized", false))));
        PsdResult parsed = new PsdPipeline().parse(
                psd, new PsdParseOptions(2, 200, 1_000_000L, 100L, 30_000L));
        PsdPreviewService service = new PsdPreviewService(tempDir.resolve("previews").toString());

        PsdPreviewService.PreviewBatch batch = service.create(psd, parsed);

        assertThat(parsed.layers()).noneMatch(PsdLayerResult::decoded);
        assertThat(batch.previews()).isEmpty();
    }

    @Test
    void empty_layers_remain_in_parse_result_without_fake_preview() throws Exception {
        Path psd = tempDir.resolve("empty.psd");
        Files.write(psd, PsdFixtures.writeRgb(8, 6, List.of(
                new PsdFixtures.LayerSpec("group bounds", false, 255, true, "norm", 0, 3, null, List.of()),
                new PsdFixtures.LayerSpec("empty group", false, 255, true, "norm", 0, 1, null, List.of()))));
        PsdResult parsed = new PsdPipeline().parse(psd, PsdParseOptions.DEFAULT);
        PsdPreviewService service = new PsdPreviewService(tempDir.resolve("previews").toString());

        PsdPreviewService.PreviewBatch batch = service.create(psd, parsed);

        assertThat(parsed.layers()).hasSize(1);
        assertThat(parsed.layers().get(0).kind()).isEqualTo("GROUP");
        assertThat(batch.previews()).isEmpty();
    }
}
