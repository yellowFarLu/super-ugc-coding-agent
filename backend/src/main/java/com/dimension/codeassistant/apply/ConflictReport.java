package com.dimension.codeassistant.apply;

import java.util.List;

public record ConflictReport(List<Conflict> conflicts) {

    public ConflictReport {
        conflicts = List.copyOf(conflicts);
    }

    public boolean blocked() {
        return !conflicts.isEmpty();
    }

    public static ConflictReport clean() {
        return new ConflictReport(List.of());
    }

    public List<String> messages() {
        return conflicts.stream().map(c -> c.type() + ": " + c.detail()).toList();
    }
}
