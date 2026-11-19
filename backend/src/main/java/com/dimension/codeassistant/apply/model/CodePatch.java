package com.dimension.codeassistant.apply.model;

import java.util.List;

import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.VariableSpec;

/**
 * 一次待应用的代码补丁：目标范围、原文、新代码、需要注册的变量与显式引用。
 */
public record CodePatch(
        String targetFile,
        Position start,
        Position end,
        String oldCode,
        String newCode,
        List<VariableSpec> declaredVariables,
        List<String> referencedSymbols) {

    public CodePatch {
        declaredVariables = List.copyOf(declaredVariables == null ? List.of() : declaredVariables);
        referencedSymbols = List.copyOf(referencedSymbols == null ? List.of() : referencedSymbols);
    }
}
