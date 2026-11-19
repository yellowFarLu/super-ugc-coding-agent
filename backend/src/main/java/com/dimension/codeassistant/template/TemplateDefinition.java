package com.dimension.codeassistant.template;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.context.model.VariableSpec;

/**
 * 模板定义：参数 schema、代码模板与需要注册的工程变量。
 */
public record TemplateDefinition(
        String id,
        String name,
        String description,
        String targetFile,
        String body,
        List<TemplateParamSchema> params,
        List<VariableDeclaration> declaredVariables) {

    public TemplateDefinition {
        params = List.copyOf(params == null ? List.of() : params);
        declaredVariables = List.copyOf(declaredVariables == null ? List.of() : declaredVariables);
    }

    /**
     * 校验用户输入：缺必填项进入 missing；非法值进入 invalid；有默认值的缺省/非法值回退并记 warning。
     */
    public TemplateValidation validate(Map<String, String> provided) {
        Map<String, String> resolved = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        List<String> invalid = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        for (TemplateParamSchema param : params) {
            String raw = provided == null ? null : provided.get(param.name());
            boolean hasValue = raw != null && !raw.isBlank();
            if (hasValue) {
                String problem = param.validateValue(raw);
                if (problem == null) {
                    resolved.put(param.name(), raw.trim());
                    continue;
                }
                if (param.defaultValue() != null) {
                    resolved.put(param.name(), param.defaultValue());
                    warnings.add(param.label() + "（" + param.name() + "）非法：" + problem
                            + "，已使用默认值 " + param.defaultValue());
                } else {
                    invalid.add(param.name());
                }
                continue;
            }
            if (param.defaultValue() != null) {
                resolved.put(param.name(), param.defaultValue());
                warnings.add(param.label() + "（" + param.name() + "）未填写，已使用默认值 " + param.defaultValue());
            } else if (param.required()) {
                missing.add(param.name());
            }
        }
        return new TemplateValidation(missing, invalid, resolved, warnings);
    }

    /**
     * 按解析后的参数渲染代码模板；存在未替换占位符时直接失败，不产出半成品。
     */
    public String render(Map<String, String> resolved) {
        String rendered = body;
        for (Map.Entry<String, String> entry : resolved.entrySet()) {
            rendered = rendered.replace("{{" + entry.getKey() + "}}", entry.getValue());
        }
        int remain = rendered.indexOf("{{");
        if (remain >= 0) {
            int end = rendered.indexOf("}}", remain);
            String placeholder = end > remain ? rendered.substring(remain, end + 2) : rendered.substring(remain);
            throw new IllegalStateException("template " + id + " has unresolved placeholder " + placeholder);
        }
        return rendered;
    }

    public List<VariableSpec> variables(Map<String, String> resolved) {
        List<VariableSpec> variables = new ArrayList<>();
        for (VariableDeclaration declaration : declaredVariables) {
            String name = resolved.get(declaration.nameParam());
            if (name == null || name.isBlank()) {
                continue;
            }
            String initialValue = declaration.initialValueParam() == null
                    ? null
                    : resolved.get(declaration.initialValueParam());
            variables.add(new VariableSpec(name, declaration.type(), initialValue));
        }
        return variables;
    }
}
