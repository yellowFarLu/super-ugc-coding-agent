package com.dimension.codeassistant.agent.runtime;

import com.dimension.codeassistant.agent.model.AgentModelRequest;
import com.dimension.codeassistant.agent.model.AgentModelResponse;
import com.dimension.codeassistant.agent.tool.ToolSchema;
import com.dimension.codeassistant.memory.AssembledPrompt;
import com.dimension.codeassistant.memory.MemoryAwarePromptAssembler;
import com.dimension.codeassistant.memory.PromptRequest;
import com.dimension.codeassistant.orchestration.ModelClient;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class AgentModelService {

    private final MemoryAwarePromptAssembler promptAssembler;
    private final ModelClient modelClient;

    public AgentModelService(MemoryAwarePromptAssembler promptAssembler, ModelClient modelClient) {
        this.promptAssembler = promptAssembler;
        this.modelClient = modelClient;
    }

    public AssembledPrompt assemble(PromptRequest request) {
        return promptAssembler.assemble(request);
    }

    public AgentModelResponse complete(AssembledPrompt prompt, String image, List<ToolSchema> tools) {
        return modelClient.completeActions(new AgentModelRequest(prompt.text(), image, tools));
    }

    /** 隔离任务（编辑器动作）的纯文本补全：不向模型提供任何工具 Schema。 */
    public ModelClient.Completion completeText(AssembledPrompt prompt, String image) {
        return modelClient.complete(prompt.text(), image);
    }
}
