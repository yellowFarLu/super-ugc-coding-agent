package com.dimension.codeassistant.memory.handoff;

import java.util.List;
import java.util.Optional;

/** 交接清单数据访问。接口便于服务层单测替换为 fake，真实实现走 JdbcTemplate。 */
public interface HandoffRepository {

    Optional<Handoff> findByTaskId(String taskId);

    List<HandoffExecutedNode> listExecutedNodes(String taskId);

    List<HandoffDataReference> listDataReferences(String taskId);

    List<HandoffAbandonedPath> listAbandonedPaths(String taskId);

    void saveExecutedNode(HandoffExecutedNode node);

    /** 同会话最近一个仍可恢复（非 COMPLETED/FAILED/CANCELLED）的任务交接。 */
    Optional<Handoff> findLatestResumableBySession(String sessionId);
}
