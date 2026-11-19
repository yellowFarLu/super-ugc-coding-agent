package com.dimension.codeassistant.template;

import java.util.List;
import java.util.Map;

/**
 * 模板参数校验结果：缺参、非法值、最终取值与回退说明。
 */
public record TemplateValidation(
        List<String> missing,
        List<String> invalid,
        Map<String, String> resolved,
        List<String> warnings) {

    public TemplateValidation {
        missing = List.copyOf(missing == null ? List.of() : missing);
        invalid = List.copyOf(invalid == null ? List.of() : invalid);
        resolved = Map.copyOf(resolved == null ? Map.of() : resolved);
        warnings = List.copyOf(warnings == null ? List.of() : warnings);
    }

    public boolean valid() {
        return missing.isEmpty() && invalid.isEmpty();
    }
}
