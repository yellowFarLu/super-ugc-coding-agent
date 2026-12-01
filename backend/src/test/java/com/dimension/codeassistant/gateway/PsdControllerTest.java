package com.dimension.codeassistant.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.psd.PsdGenerateResult;
import com.dimension.codeassistant.psd.PsdParseException;
import com.dimension.codeassistant.psd.PsdPipeline;
import com.dimension.codeassistant.psd.PsdUiService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

class PsdControllerTest {

    @TempDir
    Path tempDir;

    @Test
    void generate_ui_passes_empty_exclusions_named_directory_and_type_overrides() throws IOException {
        CapturingPsdUiService service = new CapturingPsdUiService(tempDir);
        PsdController controller = new PsdController(null, null, service, null);
        MockMultipartFile file = new MockMultipartFile("file", "ui.psd", "application/octet-stream", new byte[]{1});

        controller.generateUi(file, "", "assets/shop_ui", "{\"0\":\"BUTTON\",\"2\":\"TEXT\"}", "session-1");

        assertThat(service.indices).isEmpty();
        assertThat(service.assetDirectory).isEqualTo("assets/shop_ui");
        assertThat(service.typeOverrides).containsExactlyInAnyOrderEntriesOf(Map.of(0, "BUTTON", 2, "TEXT"));
    }

    @Test
    void generate_ui_rejects_malformed_type_overrides() {
        CapturingPsdUiService service = new CapturingPsdUiService(tempDir);
        PsdController controller = new PsdController(null, null, service, null);
        MockMultipartFile file = new MockMultipartFile("file", "ui.psd", "application/octet-stream", new byte[]{1});

        assertThatThrownBy(() -> controller.generateUi(file, null, "assets/shop_ui", "not-json", "session-1"))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("Invalid type overrides");
        assertThat(service.assetDirectory).isNull();
    }

    private static final class CapturingPsdUiService extends PsdUiService {
        private List<Integer> indices;
        private String assetDirectory;
        private Map<Integer, String> typeOverrides;

        private CapturingPsdUiService(Path tempDir) {
            super(new PsdPipeline(), null, tempDir.resolve("project").toString());
        }

        @Override
        public PsdGenerateResult generate(Path psd, List<Integer> selectedIndices, String assetDirectory,
                                          Map<Integer, String> typeOverrides) {
            this.indices = selectedIndices;
            this.assetDirectory = assetDirectory;
            this.typeOverrides = typeOverrides;
            return new PsdGenerateResult(0, 0, 0, false, null, List.of(), "", false, null, -1, -1,
                    false, null, "shop_ui");
        }
    }
}
