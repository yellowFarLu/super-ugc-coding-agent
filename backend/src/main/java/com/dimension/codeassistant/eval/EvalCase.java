package com.dimension.codeassistant.eval;

import java.util.List;

/**
 * 评测用例：input 为提问，expected 为可判定的期望结果，goldenDocs 为正确文档标识。
 */
public record EvalCase(String input, String expected, List<String> goldenDocs, String category) {

    public EvalCase {
        goldenDocs = goldenDocs == null ? List.of() : List.copyOf(goldenDocs);
    }
}
