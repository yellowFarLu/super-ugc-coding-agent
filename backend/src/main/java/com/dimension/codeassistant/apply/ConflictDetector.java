package com.dimension.codeassistant.apply;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.dimension.codeassistant.apply.model.CodePatch;
import com.dimension.codeassistant.context.ProjectContext;
import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.VariableSpec;
import org.springframework.stereotype.Component;

/**
 * 写入前冲突检测：作用域、位置漂移、变量重名、悬空引用。
 */
@Component
public class ConflictDetector {

    public ConflictReport detect(CodePatch patch, ProjectContext context) {
        List<Conflict> conflicts = new ArrayList<>();

        if (patch.targetFile() == null || !patch.targetFile().equals(context.cursor().file())) {
            conflicts.add(new Conflict(ConflictType.SCOPE_VIOLATION,
                    "patch targets " + patch.targetFile() + " but editor is on " + context.cursor().file()));
        }
        if (patch.start().line() > patch.end().line()
                || (patch.start().line() == patch.end().line()
                && patch.start().character() > patch.end().character())) {
            conflicts.add(new Conflict(ConflictType.ILLEGAL_POSITION, "start position is after end position"));
        }
        String selected = context.selection().text();
        // 只有「替换选中内容」才需要比对选区是否漂移；oldCode 为空的纯插入与选区无关。
        if (selected != null && !selected.isEmpty()
                && patch.oldCode() != null && !patch.oldCode().isEmpty()
                && !selected.equals(patch.oldCode())) {
            conflicts.add(new Conflict(ConflictType.SCOPE_VIOLATION,
                    "selection drifted: patch oldCode no longer matches current selection"));
        }

        Set<String> existing = new LinkedHashSet<>();
        for (ProjectSymbol symbol : context.symbols()) {
            existing.add(symbol.name());
        }
        Set<String> declared = new LinkedHashSet<>();
        for (VariableSpec spec : patch.declaredVariables()) {
            if (existing.contains(spec.name()) || !declared.add(spec.name())) {
                conflicts.add(new Conflict(ConflictType.DUPLICATE_VARIABLE,
                        "variable already exists or declared twice: " + spec.name()));
            }
        }
        for (String reference : patch.referencedSymbols()) {
            if (!existing.contains(reference) && !declared.contains(reference)) {
                conflicts.add(new Conflict(ConflictType.UNRESOLVED_SYMBOL,
                        "referenced symbol not found in project: " + reference));
            }
        }
        return new ConflictReport(conflicts);
    }
}
