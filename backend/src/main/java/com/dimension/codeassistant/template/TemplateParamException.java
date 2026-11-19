package com.dimension.codeassistant.template;

import java.util.List;

/**
 * 模板参数缺失或非法：不生成任何代码，也不触发写入。
 */
public class TemplateParamException extends RuntimeException {

    private final List<String> missing;
    private final List<String> invalid;

    public TemplateParamException(List<String> missing, List<String> invalid) {
        super("template params rejected: missing=" + missing + ", invalid=" + invalid);
        this.missing = List.copyOf(missing);
        this.invalid = List.copyOf(invalid);
    }

    public List<String> missing() {
        return missing;
    }

    public List<String> invalid() {
        return invalid;
    }
}
