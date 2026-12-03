package com.dimension.codeassistant.agent.runtime;

import java.util.List;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 数据库执行租约与写入步骤认领。所有认领、续约和写入步骤都直接以 agent_task 的真实状态、
 * owner 与单调 version 做 fencing，不依赖 JVM 锁；进程崩溃后只能由过期租约的唯一认领者接管。
 */
@Component
public class AgentExecutionStore {

    private static final String LEASE_UPDATE = """
            SET state = 'RUNNING',
                wait_reason = NULL,
                completed_at = NULL,
                active_session_id = session_id,
                execution_owner = ?,
                execution_version = execution_version + 1,
                execution_lease_expires_at = DATE_ADD(CURRENT_TIMESTAMP(6), INTERVAL ? SECOND)
            """;

    private final JdbcTemplate jdbcTemplate;

    public AgentExecutionStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public ExecutionLease claimStart(String taskId, String owner, int leaseSeconds) {
        int rows = jdbcTemplate.update("UPDATE agent_task " + LEASE_UPDATE
                + " WHERE task_id = ? AND state = 'PENDING'", owner, leaseSeconds, taskId);
        return claimed(taskId, rows);
    }

    public ExecutionLease claimAnswer(String taskId, String owner, int leaseSeconds) {
        int rows = jdbcTemplate.update("UPDATE agent_task " + LEASE_UPDATE
                + " WHERE task_id = ? AND state = 'WAITING_CONFIRM' AND wait_reason = 'QUESTION'",
                owner, leaseSeconds, taskId);
        return claimed(taskId, rows);
    }

    /**
     * 文档或权限确认：只接受指定等待原因的 WAITING_CONFIRM，原子切换为 RUNNING 并取得租约。
     */
    public ExecutionLease claimConfirm(String taskId, String owner, int leaseSeconds, String waitReason) {
        int rows = jdbcTemplate.update("UPDATE agent_task " + LEASE_UPDATE
                + " WHERE task_id = ? AND state = 'WAITING_CONFIRM' AND wait_reason = ?",
                owner, leaseSeconds, taskId, waitReason);
        return claimed(taskId, rows);
    }

    /**
     * SUSPENDED 直接接管；RUNNING 仅在租约已过期时可被一次原子认领。
     */
    public ExecutionLease claimResume(String taskId, String owner, int leaseSeconds) {
        int rows = jdbcTemplate.update("UPDATE agent_task " + LEASE_UPDATE
                + " WHERE task_id = ? AND (state = 'SUSPENDED'"
                + " OR (state = 'RUNNING' AND (execution_lease_expires_at IS NULL"
                + " OR execution_lease_expires_at < CURRENT_TIMESTAMP(6))))", owner, leaseSeconds, taskId);
        return claimed(taskId, rows);
    }

    /**
     * 续约即 fencing：owner/version 不匹配、任务已取消或不在 RUNNING 时拒绝。
     */
    public void renew(String taskId, ExecutionLease lease, int leaseSeconds) {
        int rows = jdbcTemplate.update("""
                UPDATE agent_task
                SET execution_lease_expires_at = DATE_ADD(CURRENT_TIMESTAMP(6), INTERVAL ? SECOND)
                WHERE task_id = ? AND state = 'RUNNING' AND execution_owner = ? AND execution_version = ?
                """, leaseSeconds, taskId, lease.owner(), lease.version());
        if (rows != 1) {
            throw new ExecutionFencedException("执行租约已失效: " + taskId);
        }
    }

    /**
     * 副作用边界：只有仍持有 RUNNING 租约的执行者才能写入并留下“已发起”记录。
     */
    public void claimWrite(String taskId, int stepIndex, String toolName, ExecutionLease lease) {
        int rows;
        try {
            rows = jdbcTemplate.update("""
                    INSERT INTO agent_write_step (task_id, step_index, tool_name, state, execution_version)
                    SELECT ?, ?, ?, 'STARTED', ?
                    FROM agent_task
                    WHERE task_id = ? AND state = 'RUNNING' AND execution_owner = ?
                      AND execution_version = ? AND execution_lease_expires_at > CURRENT_TIMESTAMP(6)
                    """, taskId, stepIndex, toolName, lease.version(), taskId, lease.owner(), lease.version());
        } catch (DataIntegrityViolationException ex) {
            throw new ExecutionFencedException("写入步骤已被认领，禁止重复执行: " + taskId, ex);
        }
        if (rows != 1) {
            throw new ExecutionFencedException("任务已取消或写入未获当前执行者授权: " + taskId);
        }
    }

    /**
     * 工具返回后标记完成；取消先提交时这里失败，STARTED 记录保留为“完成状态未知”。
     */
    public void completeWrite(String taskId, int stepIndex, ExecutionLease lease) {
        int rows = jdbcTemplate.update("""
                UPDATE agent_write_step w
                JOIN agent_task t ON t.task_id = w.task_id
                SET w.state = 'COMPLETED', w.completed_at = CURRENT_TIMESTAMP(6)
                WHERE w.task_id = ? AND w.step_index = ? AND t.state = 'RUNNING'
                  AND t.execution_owner = ? AND t.execution_version = ?
                """, taskId, stepIndex, lease.owner(), lease.version());
        if (rows != 1) {
            throw new ExecutionFencedException("写入结果已无法归属当前执行者: " + taskId);
        }
    }

    /**
     * 工具在真正调用前就被文档门、参数或权限门阻止时撤销“已发起”记录，避免把未执行步骤误标为已完成。
     */
    public void releaseWrite(String taskId, int stepIndex, ExecutionLease lease) {
        jdbcTemplate.update("""
                DELETE FROM agent_write_step
                WHERE task_id = ? AND step_index = ? AND state = 'STARTED' AND execution_version = ?
                """, taskId, stepIndex, lease.version());
    }

    public List<Integer> startedWrites(String taskId) {
        return jdbcTemplate.queryForList("""
                SELECT step_index FROM agent_write_step
                WHERE task_id = ? AND state = 'STARTED' ORDER BY step_index
                """, Integer.class, taskId);
    }

    private ExecutionLease claimed(String taskId, int rows) {
        if (rows != 1) {
            throw new ExecutionFencedException("任务已被其他执行者认领: " + taskId);
        }
        return jdbcTemplate.queryForObject("""
                SELECT execution_owner, execution_version FROM agent_task WHERE task_id = ?
                """, (rs, rowNum) -> new ExecutionLease(rs.getString("execution_owner"),
                rs.getLong("execution_version")), taskId);
    }
}
