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
import com.dimension.codeassistant.context.model.SymbolType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 组装工程上下文，并标记选中片段中引用了但工程内不存在的符号（悬空引用）。
 */
@Service
public class ProjectContextService {

    private static final Logger log = LoggerFactory.getLogger(ProjectContextService.class);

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
        return assemble(sessionId, null);
    }

    /**
     * 按工作范围（剧情/函数/UI界面）过滤注入的工程符号后再装配。scope 为空不过滤。
     */
    public ProjectContext assemble(String sessionId, String scope) {
        List<ProjectSymbol> symbols = filterByScope(editorBridge.listProjectSymbols(), scope);
        return assemble(editorBridge.getCursorContext(), editorBridge.getSelection(), symbols);
    }

    /**
     * 安全装配：editor-host 不可达时返回 null，不阻断聊天主链路。
     */
    public ProjectContext assembleSafely(String sessionId) {
        return assembleSafely(sessionId, null);
    }

    public ProjectContext assembleSafely(String sessionId, String scope) {
        try {
            return assemble(sessionId, scope);
        } catch (EditorBridgeException ex) {
            log.warn("editor context unavailable for session {}: {}", sessionId, ex.getMessage());
            return null;
        }
    }

    /**
     * 范围 → 允许注入的符号类型映射。未知范围返回原列表（不过滤）。
     */
    static List<ProjectSymbol> filterByScope(List<ProjectSymbol> symbols, String scope) {
        if (symbols == null || symbols.isEmpty() || scope == null || scope.isBlank()) {
            return symbols;
        }
        Set<SymbolType> allowed = switch (scope.trim()) {
            case "函数" -> Set.of(SymbolType.FUNCTION);
            case "UI界面" -> Set.of(SymbolType.UI, SymbolType.ASSET);
            case "剧情" -> Set.of(SymbolType.VARIABLE, SymbolType.FUNCTION);
            default -> null;
        };
        if (allowed == null) {
            return symbols;
        }
        return symbols.stream().filter(s -> allowed.contains(s.type())).toList();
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
