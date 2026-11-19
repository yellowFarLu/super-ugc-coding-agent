package com.dimension.codeassistant.context;

import java.util.List;

import com.dimension.codeassistant.context.model.CursorContext;
import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.Selection;

/**
 * 一次生成所需的工程上下文：光标、选中文本、工程符号、未解析引用。
 */
public record ProjectContext(
        CursorContext cursor,
        Selection selection,
        List<ProjectSymbol> symbols,
        List<String> unresolvedSymbols) {

    public ProjectContext {
        symbols = List.copyOf(symbols);
        unresolvedSymbols = List.copyOf(unresolvedSymbols);
    }
}
