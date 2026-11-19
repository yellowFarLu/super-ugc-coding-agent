package com.dimension.codeassistant.context;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.dimension.codeassistant.context.model.CursorContext;
import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.Selection;
import org.springframework.stereotype.Service;

/**
 * 组装工程上下文，并标记选中片段中引用了但工程内不存在的符号（悬空引用）。
 */
@Service
public class ProjectContextService {

    private static final Pattern STRING_LITERAL = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^'\\\\]|\\\\.)*'");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern DECLARATION = Pattern.compile(
            "\\b(?:local\\s+)?function\\s+([A-Za-z_][A-Za-z0-9_]*)|\\blocal\\s+([A-Za-z_][A-Za-z0-9_]*)");
    private static final Set<String> KEYWORDS = Set.of(
            "local", "function", "end", "if", "then", "else", "elseif", "for", "while", "do", "return",
            "break", "repeat", "until", "in", "and", "or", "not", "nil", "true", "false", "self",
            "print", "pairs", "ipairs", "string", "table", "math", "tostring", "tonumber", "type");

    private final EditorBridge editorBridge;

    public ProjectContextService(EditorBridge editorBridge) {
        this.editorBridge = editorBridge;
    }

    public ProjectContext assemble(String sessionId) {
        return assemble(editorBridge.getCursorContext(), editorBridge.getSelection(), editorBridge.listProjectSymbols());
    }

    public static ProjectContext assemble(CursorContext cursor, Selection selection, List<ProjectSymbol> symbols) {
        Set<String> known = new LinkedHashSet<>();
        for (ProjectSymbol symbol : symbols) {
            known.add(symbol.name());
        }
        String text = selection.text() == null ? "" : selection.text();
        known.addAll(declaredNames(text));
        String codeOnly = STRING_LITERAL.matcher(text).replaceAll(" ");

        Set<String> unresolved = new TreeSet<>();
        Matcher matcher = IDENTIFIER.matcher(codeOnly);
        while (matcher.find()) {
            String identifier = matcher.group();
            if (!KEYWORDS.contains(identifier) && !known.contains(identifier)) {
                unresolved.add(identifier);
            }
        }
        return new ProjectContext(cursor, selection, new ArrayList<>(symbols), new ArrayList<>(unresolved));
    }

    private static Set<String> declaredNames(String text) {
        Set<String> names = new LinkedHashSet<>();
        Matcher matcher = DECLARATION.matcher(text);
        while (matcher.find()) {
            if (matcher.group(1) != null) {
                names.add(matcher.group(1));
            }
            if (matcher.group(2) != null) {
                names.add(matcher.group(2));
            }
        }
        return names;
    }
}
