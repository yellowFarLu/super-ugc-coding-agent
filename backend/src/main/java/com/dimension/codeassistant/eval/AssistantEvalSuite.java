package com.dimension.codeassistant.eval;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.observability.BaselineMetrics;
import com.dimension.codeassistant.observability.MetricsCalculator;
import com.dimension.codeassistant.observability.TraceEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * 助手评测套件 v0：固定五组用例，执行委托 wiki-Agent EvalRunner；
 * 指标沿用过程指标口径，无样本时返回 missing。
 */
@Component
public class AssistantEvalSuite {

    public static final String RESOURCE = "eval/cases/assistant-v0.jsonl";
    public static final List<String> GROUPS = List.of("codegen", "api_query", "fix", "template", "screenshot");

    private final ObjectMapper objectMapper;
    private volatile List<EvalCase> cached;

    public AssistantEvalSuite(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public List<EvalCase> cases() {
        List<EvalCase> loaded = cached;
        if (loaded != null) {
            return loaded;
        }
        synchronized (this) {
            if (cached == null) {
                cached = load();
            }
            return cached;
        }
    }

    public Map<String, List<EvalCase>> groups() {
        Map<String, List<EvalCase>> grouped = new LinkedHashMap<>();
        for (String group : GROUPS) {
            grouped.put(group, new ArrayList<>());
        }
        for (EvalCase evalCase : cases()) {
            List<EvalCase> bucket = grouped.get(evalCase.category());
            if (bucket == null) {
                throw new EvalCaseValidationException("unknown assistant eval category: " + evalCase.category());
            }
            bucket.add(evalCase);
        }
        return grouped;
    }

    public BaselineMetrics metrics(List<TraceEvent> events) {
        return MetricsCalculator.calculate(events);
    }

    private List<EvalCase> load() {
        List<EvalCase> result = new ArrayList<>();
        ClassPathResource resource = new ClassPathResource(RESOURCE);
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                CaseDto dto = objectMapper.readValue(trimmed, CaseDto.class);
                EvalCase evalCase = new EvalCase(dto.input(), dto.expected(), dto.goldenDocs(), dto.category());
                validate(evalCase, lineNumber);
                result.add(evalCase);
            }
        } catch (IOException ex) {
            throw new IllegalStateException("cannot read " + RESOURCE, ex);
        }
        return List.copyOf(result);
    }

    private void validate(EvalCase evalCase, int lineNumber) {
        if (evalCase.input() == null || evalCase.input().isBlank()) {
            throw new EvalCaseValidationException("assistant eval input missing at line " + lineNumber);
        }
        if (evalCase.expected() == null || evalCase.expected().isBlank()) {
            throw new EvalCaseValidationException("assistant eval expected missing at line " + lineNumber);
        }
        if (evalCase.category() == null || !GROUPS.contains(evalCase.category())) {
            throw new EvalCaseValidationException("assistant eval category invalid at line " + lineNumber);
        }
    }

    record CaseDto(String input, String expected, List<String> goldenDocs, String category) {
    }
}
