package com.dimension.codeassistant.agent.task;

import java.util.List;

public record AgentTaskView(AgentTask task, ProductDocument document, List<AgentTaskEvent> recentEvents) {
}
