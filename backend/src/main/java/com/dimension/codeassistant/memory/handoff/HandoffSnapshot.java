package com.dimension.codeassistant.memory.handoff;

import java.util.List;

public record HandoffSnapshot(
        String taskId,
        String userId,
        String sessionId,
        String originalRequest,
        String currentGoal,
        Integer confirmedDocumentVersion,
        List<CompletedNode> completedNodes,
        List<DataRef> dataRefs,
        String waitingAction,
        List<String> unresolvedIssues,
        List<AbandonedPath> abandonedPaths,
        long version) {

    public HandoffSnapshot {
        completedNodes = List.copyOf(completedNodes);
        dataRefs = List.copyOf(dataRefs);
        unresolvedIssues = List.copyOf(unresolvedIssues);
        abandonedPaths = List.copyOf(abandonedPaths);
    }

    public record CompletedNode(String stepId, String summary) {
    }

    public record DataRef(String refKey, String refType, String refValue) {
    }

    public record AbandonedPath(String path, String reason) {
    }
}
