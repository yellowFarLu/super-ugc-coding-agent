package com.dimension.codeassistant.tool;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * 工具定义：权限等级 + 用户级覆盖规则（不可变，链式方法返回新实例）。
 */
public record ToolDefinition(
        String name,
        ToolPermission permission,
        Set<String> deniedUsers,
        Set<String> askUsers,
        Set<String> allowedUsers) {

    public ToolDefinition {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(permission, "permission");
        deniedUsers = Set.copyOf(deniedUsers == null ? Set.of() : deniedUsers);
        askUsers = Set.copyOf(askUsers == null ? Set.of() : askUsers);
        allowedUsers = Set.copyOf(allowedUsers == null ? Set.of() : allowedUsers);
    }

    public static ToolDefinition of(String name, ToolPermission permission) {
        return new ToolDefinition(name, permission, Set.of(), Set.of(), Set.of());
    }

    public ToolDefinition denyFor(String userId) {
        Set<String> next = new LinkedHashSet<>(deniedUsers);
        next.add(userId);
        return new ToolDefinition(name, permission, next, askUsers, allowedUsers);
    }

    public ToolDefinition askFor(String userId) {
        Set<String> next = new LinkedHashSet<>(askUsers);
        next.add(userId);
        return new ToolDefinition(name, permission, deniedUsers, next, allowedUsers);
    }

    public ToolDefinition allowFor(String userId) {
        Set<String> next = new LinkedHashSet<>(allowedUsers);
        next.add(userId);
        return new ToolDefinition(name, permission, deniedUsers, askUsers, next);
    }
}
