package com.dimension.codeassistant.eval;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

/**
 * 评测用例导入：校验必填、按 input 哈希去重、落库。评测执行委托 wiki-Agent EvalRunner。
 */
@Service
public class EvalCaseImporter {

    private final EvalCaseRepository repository;
    private final ObjectMapper objectMapper;

    public EvalCaseImporter(EvalCaseRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    public ImportResult importCases(List<EvalCase> cases) {
        int duplicates = 0;
        int imported = 0;
        for (EvalCase evalCase : cases) {
            validate(evalCase);
            String hash = sha256(evalCase.input());
            String goldenDocsJson = toJson(evalCase.goldenDocs());
            boolean saved = repository.saveIfAbsent(
                    UUID.randomUUID().toString(), hash, evalCase, goldenDocsJson);
            if (saved) {
                imported++;
            } else {
                duplicates++;
            }
        }
        return new ImportResult(cases.size(), imported, duplicates);
    }

    public ImportResult importJsonl(String jsonl) {
        if (jsonl == null || jsonl.isBlank()) {
            throw new EvalCaseValidationException("jsonl content must not be blank");
        }
        List<EvalCase> cases = new ArrayList<>();
        String[] lines = jsonl.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            try {
                EvalCaseDto dto = objectMapper.readValue(line, EvalCaseDto.class);
                cases.add(new EvalCase(dto.input(), dto.expected(), dto.goldenDocs(), dto.category()));
            } catch (JsonProcessingException ex) {
                throw new EvalCaseValidationException("invalid jsonl at line " + (i + 1), ex);
            }
        }
        return importCases(cases);
    }

    private void validate(EvalCase evalCase) {
        if (evalCase.input() == null || evalCase.input().isBlank()) {
            throw new EvalCaseValidationException("input must not be blank");
        }
        if (evalCase.expected() == null || evalCase.expected().isBlank()) {
            throw new EvalCaseValidationException("expected must not be blank");
        }
        if (evalCase.category() == null || evalCase.category().isBlank()) {
            throw new EvalCaseValidationException("category must not be blank");
        }
    }

    private String toJson(List<String> goldenDocs) {
        try {
            return objectMapper.writeValueAsString(goldenDocs);
        } catch (JsonProcessingException ex) {
            throw new EvalCaseValidationException("failed to serialize goldenDocs", ex);
        }
    }

    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public record ImportResult(int total, int imported, int duplicates) {
    }

    record EvalCaseDto(String input, String expected, List<String> goldenDocs, String category) {
    }
}
