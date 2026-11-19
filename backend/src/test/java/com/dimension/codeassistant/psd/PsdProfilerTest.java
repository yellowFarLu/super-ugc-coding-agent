package com.dimension.codeassistant.psd;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PsdProfilerTest {

    @TempDir
    Path tempDir;

    private final PsdProfiler profiler = new PsdProfiler();

    @Test
    void reports_all_five_stages_for_real_psd() throws IOException {
        byte[] psd = PsdFixtures.writeRgb(32, 32, List.of(
                new PsdFixtures.LayerSpec("背景", false),
                new PsdFixtures.LayerSpec("按钮_确定", true),
                new PsdFixtures.LayerSpec("文字_标题", false)));
        Path file = tempDir.resolve("sample.psd");
        Files.write(file, psd);

        ProfileReport report = profiler.profile(file);

        assertThat(report.width()).isEqualTo(32);
        assertThat(report.height()).isEqualTo(32);
        assertThat(report.depth()).isEqualTo(8);
        assertThat(report.layerCount()).isEqualTo(3);
        assertThat(report.stageMicros().keySet())
                .containsExactlyInAnyOrderElementsOf(ProfileReport.STAGES);
        assertThat(report.totalMicros()).isGreaterThan(0);
    }

    @Test
    void rejects_non_psd_file() throws IOException {
        Path file = tempDir.resolve("bad.psd");
        Files.write(file, ("NOPE" + "x".repeat(30)).getBytes());

        assertThatThrownBy(() -> profiler.profile(file))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("signature");
    }

    @Test
    void rejects_truncated_psd() throws IOException {
        byte[] psd = PsdFixtures.writeRgb(16, 16, List.of(new PsdFixtures.LayerSpec("背景", false)));
        Path file = tempDir.resolve("truncated.psd");
        Files.write(file, java.util.Arrays.copyOf(psd, 20));

        assertThatThrownBy(() -> profiler.profile(file))
                .isInstanceOf(PsdParseException.class);
    }
}
