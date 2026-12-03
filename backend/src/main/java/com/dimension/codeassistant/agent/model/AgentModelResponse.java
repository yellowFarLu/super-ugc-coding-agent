package com.dimension.codeassistant.agent.model;

import com.dimension.codeassistant.orchestration.ModelClient;
import java.util.List;

public record AgentModelResponse(List<AgentAction> actions, ModelClient.Usage usage) {
}
