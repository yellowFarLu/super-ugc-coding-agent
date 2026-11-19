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

    /**
     * DANGER 工具在完成二次授权后才允许执行；其余沿用常规权限门。
     */
    public ToolDecision decideWithApproval(String userId, ToolDefinition tool, boolean approved) {
        if (tool.permission() == ToolPermission.DANGER) {
            return approved
                    ? ToolDecision.allow("dangerous tool approved by second factor")
                    : ToolDecision.deny("dangerous tool requires approval");
        }
        return decide(userId, tool);
    }
}
