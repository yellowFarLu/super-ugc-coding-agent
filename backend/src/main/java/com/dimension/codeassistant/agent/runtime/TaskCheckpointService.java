package com.dimension.codeassistant.agent.runtime;

import com.dimension.codeassistant.agent.model.AgentAction;
import com.dimension.codeassistant.agent.task.AgentTask;
import com.dimension.codeassistant.agent.tool.ToolResult;
import com.dimension.codeassistant.memory.handoff.HandoffSnapshot;
import com.dimension.codeassistant.memory.handoff.HandoffStore;
import com.dimension.codeassistant.memory.handoff.HandoffUpdate;
import com.dimension.codeassistant.session.MessageRepository;
import com.dimension.codeassistant.taskplan.CheckpointStore;
import com.dimension.codeassistant.taskplan.TaskCheckpoint;
import com.dimension.codeassistant.taskplan.TaskState;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TaskCheckpointService {

    private final CheckpointStore checkpointStore;
    private final HandoffStore handoffStore;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final MessageRepository messageRepository;

    public TaskCheckpointService(CheckpointStore checkpointStore, HandoffStore handoffStore,
                                 JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                                 MessageRepository messageRepository) {
        this.checkpointStore = checkpointStore;
        this.handoffStore = handoffStore;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.messageRepository = messageRepository;
    }

    /**
     * 以数据库真实 RUNNING + owner + version + 未过期租约做 fencing 后写检查点/交接。
     */
    @Transactional
    public void saveFenced(AgentTask task, ExecutionLease lease, int stepIndex, TaskState state,
                           RuntimeCheckpoint checkpoint, String waitingAction) {
        lockRunning(task.taskId(), lease);
        save(task, stepIndex, state, checkpoint, waitingAction);
    }

    /**
     * 最终助手消息、完成检查点/交接与 COMPLETED 迁移在同一短事务内提交；
     * 提交后其他事务才能看到完整回答与终态，取消先提交时这里整体失败且不留下任何完成写入。
     */
    @Transactional
    public void completeFenced(AgentTask task, ExecutionLease lease, int stepIndex,
                               RuntimeCheckpoint checkpoint, String answer) {
        completeFenced(task, lease, stepIndex, checkpoint, answer, true);
    }

    /**
     * 隔离任务（编辑器动作等）不写聊天会话消息，只提交检查点与终态。
     */
    @Transactional
    public void completeFenced(AgentTask task, ExecutionLease lease, int stepIndex,
                               RuntimeCheckpoint checkpoint, String answer, boolean persistSessionMessage) {
        lockRunning(task.taskId(), lease);
        if (persistSessionMessage) {
            messageRepository.append(newId(), task.sessionId(), "ASSISTANT", answer, null);
        }
        save(task, stepIndex, TaskState.COMPLETED, checkpoint, null);
        int rows = jdbcTemplate.update("""
                UPDATE agent_task
                SET state = 'COMPLETED', wait_reason = NULL, active_session_id = NULL,
                    completed_at = CURRENT_TIMESTAMP(6), execution_owner = NULL,
                    execution_lease_expires_at = NULL
                WHERE task_id = ? AND state = 'RUNNING'
                  AND execution_owner = ? AND execution_version = ?
                """, task.taskId(), lease.owner(), lease.version());
        if (rows != 1) {
            throw new ExecutionFencedException("完成提交时执行租约已失效: " + task.taskId());
        }
    }

    private void lockRunning(String taskId, ExecutionLease lease) {
        List<Integer> held = jdbcTemplate.queryForList("""
                SELECT 1 FROM agent_task
                WHERE task_id = ? AND state = 'RUNNING' AND execution_owner = ?
                  AND execution_version = ? AND execution_lease_expires_at > CURRENT_TIMESTAMP(6)
                FOR UPDATE
                """, Integer.class, taskId, lease.owner(), lease.version());
        if (held.isEmpty()) {
            throw new ExecutionFencedException("执行租约已失效，禁止写入任务状态: " + taskId);
        }
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    @Transactional
    public void save(AgentTask task, int stepIndex, TaskState state,
                     RuntimeCheckpoint checkpoint, String waitingAction) {
        checkpointStore.save(task.taskId(), stepIndex, state, write(checkpoint));
        List<HandoffSnapshot.CompletedNode> nodes = checkpoint.completedActions().stream()
                .map(action -> new HandoffSnapshot.CompletedNode(
                        "step-" + action.stepIndex(), action.type() + ":" + action.summary()))
                .toList();
        HandoffSnapshot handoff = new HandoffSnapshot(
                task.taskId(), task.userId(), task.sessionId(), checkpoint.originalRequest(),
                checkpoint.currentUserInput(), null, nodes, List.of(), waitingAction,
                checkpoint.pendingQuestion() == null ? List.of() : List.of(checkpoint.pendingQuestion()),
                List.of(), stepIndex + 1L);
        handoffStore.synchronize(new HandoffUpdate(handoff, stepIndex));
        jdbcTemplate.update("UPDATE agent_task SET current_step = ? WHERE task_id = ?",
                stepIndex, task.taskId());
    }

    public RuntimeCheckpoint requireLatest(String taskId) {
        TaskCheckpoint checkpoint = checkpointStore.resume(taskId)
                .orElseThrow(() -> new IllegalStateException("任务检查点不可用，禁止恢复: " + taskId));
        Integer currentStep = jdbcTemplate.queryForObject(
                "SELECT current_step FROM agent_task WHERE task_id = ?", Integer.class, taskId);
        if (currentStep == null || currentStep != checkpoint.stepIndex()) {
            throw new IllegalStateException("任务当前步骤与检查点不一致，禁止恢复: " + taskId);
        }
        try {
            return objectMapper.readValue(checkpoint.payloadJson(), RuntimeCheckpoint.class);
        } catch (Exception ex) {
            throw new IllegalStateException("任务检查点不可读，禁止恢复: " + taskId, ex);
        }
    }

    private String write(RuntimeCheckpoint checkpoint) {
        try {
            return objectMapper.writeValueAsString(checkpoint);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot serialize runtime checkpoint", ex);
        }
    }

    public record RuntimeCheckpoint(
            String originalRequest,
            String currentUserInput,
            String currentTurnId,
            String projectId,
            String image,
            String scope,
            String projectContext,
            List<Clarification> clarifications,
            String pendingQuestion,
            List<ToolResult> toolResults,
            int nextStep,
            int modelTurns,
            int protocolCorrections,
            List<CompletedAction> completedActions,
            String protocolError,
            List<AgentAction> pendingActions) {

        public RuntimeCheckpoint {
            clarifications = List.copyOf(clarifications == null ? List.of() : clarifications);
            toolResults = List.copyOf(toolResults == null ? List.of() : toolResults);
            completedActions = List.copyOf(completedActions == null ? List.of() : completedActions);
            pendingActions = List.copyOf(pendingActions == null ? List.of() : pendingActions);
        }

        public static RuntimeCheckpoint initial(StartTask command, String turnId) {
            return initial(command, turnId, command.message());
        }

        /**
         * 原始需求保持用户原文，当前输入可携带续接上下文（例如短确认词补全上一轮待选项）。
         */
        public static RuntimeCheckpoint initial(StartTask command, String turnId, String currentUserInput) {
            return new RuntimeCheckpoint(command.message(), currentUserInput, turnId, command.projectId(),
                    command.image(), command.scope(), command.projectContext(), List.of(), null, List.of(),
                    1, 0, 0, List.of(), null, List.of());
        }
    }

    public record Clarification(String question, String answer) {
    }

    public record CompletedAction(int stepIndex, String type, String summary) {
    }
}
