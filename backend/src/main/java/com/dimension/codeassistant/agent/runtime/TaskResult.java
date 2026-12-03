package com.dimension.codeassistant.agent.runtime;

import com.dimension.codeassistant.agent.task.AgentTaskView;
import com.dimension.codeassistant.agent.task.WaitReason;
import com.dimension.codeassistant.clarify.ClarifyCard;
import com.dimension.codeassistant.taskplan.TaskState;
import java.util.List;

public record TaskResult(
        String taskId,
        String turnId,
        TaskState state,
        WaitReason waitReason,
        String content,
        List<String> codeBlocks,
        ClarifyCard clarify,
        AgentTaskView taskView) {

    public TaskResult {
        codeBlocks = List.copyOf(codeBlocks == null ? List.of() : codeBlocks);
    }
}
