package com.dimension.codeassistant.tool;

import org.springframework.stereotype.Component;

/**
 * 权限门：显式 deny > 显式 ask > 显式 allow > 权限默认值。
 */
@Component
public class ToolPolicy {

    public ToolDecision decide(String userId, ToolDefinition tool) {
        if (tool.deniedUsers().contains(userId)) {
            return ToolDecision.deny("user explicitly denied for tool " + tool.name());
        }
        if (tool.askUsers().contains(userId)) {
            return ToolDecision.ask("user requires confirmation for tool " + tool.name());
        }
        if (tool.allowedUsers().contains(userId)) {
            return ToolDecision.allow("user explicitly allowed for tool " + tool.name());
        }
        return switch (tool.permission()) {
            case READ -> ToolDecision.allow("read-only tool");
            case WRITE -> ToolDecision.ask("write tool requires confirmation");
            case DANGER -> ToolDecision.deny("dangerous tool requires approval");
        };
    }
}
