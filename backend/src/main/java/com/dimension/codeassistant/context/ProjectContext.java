package com.dimension.codeassistant.context;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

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

    private static final Pattern JS_HINT = Pattern.compile(
            "console\\s*\\.|=>|\\b(let|const|var)\\s+[A-Za-z_$]|function\\s*[A-Za-z_$0-9]*\\s*\\([^)]*\\)\\s*\\{");

    /** 按实际代码而非历史文件扩展名识别提示词语境。 */
    public static String detectLanguage(String code) {
        return code != null && JS_HINT.matcher(code).find() ? "javascript" : "lua";
    }

    /**
     * 把工程上下文渲染成可拼进模型 prompt 的文本片段。无信息时返回空串。
     */
    public String toPromptFragment(String scope) {
        StringBuilder sb = new StringBuilder();
        sb.append("【工程上下文】\n");
        if (scope != null && !scope.isBlank()) {
            sb.append("当前工作范围: ").append(scope).append("\n");
        }
        if (cursor != null) {
            sb.append("当前文件: ").append(cursor.file())
                    .append("; 光标: (").append(cursor.position().line())
                    .append(",").append(cursor.position().character()).append(")\n");
        }
        if (selection != null && selection.text() != null && !selection.text().isBlank()) {
            String language = detectLanguage(selection.text());
            sb.append("当前代码语言: ").append("javascript".equals(language) ? "JavaScript" : "Lua").append("\n");
            sb.append("选中代码:\n```").append(language).append("\n")
                    .append(selection.text()).append("\n```\n");
        }
        if (symbols != null && !symbols.isEmpty()) {
            String joined = symbols.stream()
                    .map(s -> s.name() + "(" + s.type() + ")")
                    .collect(Collectors.joining(", "));
            sb.append("工程符号(变量/函数/素材/UI): ").append(joined).append("\n");
        }
        if (unresolvedSymbols != null && !unresolvedSymbols.isEmpty()) {
            sb.append("注意: 选中代码引用了但工程内不存在的符号: ")
                    .append(String.join(", ", unresolvedSymbols)).append("\n");
        }
        return sb.toString();
    }
}
