package com.dimension.codeassistant.agent.runtime;

import com.dimension.codeassistant.agent.task.AgentTaskView;
import com.dimension.codeassistant.agent.task.ProductDocument;
import com.dimension.codeassistant.orchestration.ChatResponse;

/**
 * 将 Runtime 的 TaskResult 投影为旧 /api/chat 的 ChatResponse。
 * enrichedRequirement 仅在存在当前产品文档时投影为文档 Markdown，否则保持旧语义 null。
 */
public final class ChatResponseProjector {

    public ChatResponse project(TaskResult result) {
        AgentTaskView view = result.taskView();
        ProductDocument document = view == null ? null : view.document();
        String enriched = document == null ? null : document.markdown();
        Integer documentVersion = null;
        if (document != null) {
            documentVersion = document.version();
        } else if (view != null && view.task() != null) {
            documentVersion = view.task().currentDocumentVersion();
        }
        return new ChatResponse(result.turnId(), result.content(), result.codeBlocks(), result.clarify(),
                enriched, result.taskId(), documentVersion);
    }
}
