package com.dimension.codeassistant.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class EvalCaseImporterTest {

    @Autowired
    private EvalCaseImporter importer;

    @Autowired
    private EvalCaseRepository repository;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
    }

    @Test
    void rejects_case_missing_expected() {
        assertThatThrownBy(() -> importer.importCases(
                List.of(new EvalCase("in", null, List.of(), "codegen"))))
                .isInstanceOf(EvalCaseValidationException.class)
                .hasMessageContaining("expected");
    }

    @Test
    void rejects_case_missing_category() {
        assertThatThrownBy(() -> importer.importCases(
                List.of(new EvalCase("in", "out", List.of(), " "))))
                .isInstanceOf(EvalCaseValidationException.class)
                .hasMessageContaining("category");
    }

    @Test
    void deduplicates_by_input_hash() {
        List<EvalCase> cases = List.of(
                new EvalCase("同一问题", "期望 A", List.of(), "codegen"),
                new EvalCase("同一问题", "期望 B", List.of(), "codegen"),
                new EvalCase("另一个问题", "期望 C", List.of("course/995"), "template"));

        EvalCaseImporter.ImportResult first = importer.importCases(cases);
        assertThat(first).isEqualTo(new EvalCaseImporter.ImportResult(3, 2, 1));

        EvalCaseImporter.ImportResult second = importer.importCases(cases);
        assertThat(second).isEqualTo(new EvalCaseImporter.ImportResult(3, 0, 3));
        assertThat(repository.count()).isEqualTo(2);
    }

    @Test
    void imports_v0_jsonl_into_five_categories() throws IOException {
        String jsonl = readResource("/eval/cases/v0.jsonl");

        EvalCaseImporter.ImportResult result = importer.importJsonl(jsonl);

        assertThat(result.total()).isEqualTo(10);
        assertThat(result.imported()).isEqualTo(10);
        assertThat(repository.count()).isEqualTo(10);
        assertThat(repository.countByCategory("codegen")).isEqualTo(2);
        assertThat(repository.countByCategory("api_query")).isEqualTo(2);
        assertThat(repository.countByCategory("fix")).isEqualTo(2);
        assertThat(repository.countByCategory("template")).isEqualTo(2);
        assertThat(repository.countByCategory("screenshot")).isEqualTo(2);
    }

    @Test
    void rejects_malformed_jsonl_with_line_number() {
        assertThatThrownBy(() -> importer.importJsonl("{\"input\":\"a\"}\nnot-json"))
                .isInstanceOf(EvalCaseValidationException.class)
                .hasMessageContaining("line 2");
    }

    private String readResource(String path) throws IOException {
        try (InputStream in = getClass().getResourceAsStream(path)) {
            assertThat(in).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
