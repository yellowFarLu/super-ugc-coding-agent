package com.dimension.codeassistant.tool;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

/**
 * 工具注册表：所有编辑器写操作必须经此调度，并先通过权限门。
 */
@Component
public class ToolRegistry {

    private final ToolPolicy policy;
    private final Map<String, ToolDefinition> tools = new LinkedHashMap<>();

    public ToolRegistry(ToolPolicy policy) {
        this.policy = policy;
    }

    public synchronized void register(ToolDefinition definition) {
        tools.put(definition.name(), definition);
    }

    public ToolDefinition get(String name) {
        ToolDefinition definition = tools.get(name);
        if (definition == null) {
            throw new IllegalArgumentException("unknown tool: " + name);
        }
        return definition;
    }

    public List<ToolDefinition> list() {
        return List.copyOf(tools.values());
    }

    public ToolDecision decide(String userId, String toolName) {
        return policy.decide(userId, get(toolName));
    }

    public void registerAll(Collection<ToolDefinition> definitions) {
        definitions.forEach(this::register);
    }
}
