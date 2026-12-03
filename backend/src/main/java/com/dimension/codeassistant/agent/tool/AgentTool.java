package com.dimension.codeassistant.agent.tool;

import com.dimension.codeassistant.tool.ToolPermission;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;

/**
 * Implementations must enforce an internal operation deadline compatible with {@link #timeout()}
 * and cooperate with thread interruption. Non-cooperative tools without a separate side-effect
 * safety guarantee are forbidden. A gateway timeout bounds only the caller's wait: completion and
 * side effects are then unknown, so the call must not be retried automatically.
 */
public interface AgentTool {

    String name();

    default String description() {
        return "";
    }

    ToolPermission permission();

    JsonNode inputSchema();

    Duration timeout();

    ToolResult execute(ToolCommand command, ToolExecutionContext context);
}
