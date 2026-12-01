-- 交接清单（长期记忆二）：4 层结构，按 taskId 聚合，与任务检查点同步。
-- 第一层「用户原始需求」落在主表 original_requirement，渲染时必须位于所有层之前。

-- 1) 交接主表：一个任务一条，original_requirement 为第一层且 NOT NULL。
CREATE TABLE IF NOT EXISTS handoff (
    task_id              VARCHAR(64)  NOT NULL,
    user_id              VARCHAR(64)  NOT NULL,
    session_id           VARCHAR(64)  NULL,
    status               VARCHAR(32)  NOT NULL,
    original_requirement TEXT         NOT NULL,
    current_goal         TEXT         NULL,
    confirmed_doc_version VARCHAR(64) NULL,
    waiting_action       VARCHAR(64)  NULL,
    open_questions       TEXT         NULL,
    version              INT          NOT NULL DEFAULT 0,
    created_at           TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at           TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (task_id),
    KEY idx_handoff_user_session (user_id, session_id, updated_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

-- 2) 已执行节点：与 task_checkpoint 同步，主键 (task_id, step_index) 保证幂等。
CREATE TABLE IF NOT EXISTS handoff_executed_node (
    task_id      VARCHAR(64)  NOT NULL,
    step_index   INT          NOT NULL,
    node_type    VARCHAR(64)  NULL,
    node_summary TEXT         NULL,
    created_at   TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (task_id, step_index)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

-- 3) 数据引用：关键产物引用与数据引用。
CREATE TABLE IF NOT EXISTS handoff_data_reference (
    ref_id     BIGINT       NOT NULL AUTO_INCREMENT,
    task_id    VARCHAR(64)  NOT NULL,
    ref_type   VARCHAR(32)  NULL,
    ref_name   VARCHAR(255) NULL,
    ref_value  TEXT         NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (ref_id),
    KEY idx_handoff_data_task (task_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

-- 4) 放弃路径：已放弃路径及原因。
CREATE TABLE IF NOT EXISTS handoff_abandoned_path (
    path_id     BIGINT       NOT NULL AUTO_INCREMENT,
    task_id     VARCHAR(64)  NOT NULL,
    path_summary TEXT        NULL,
    reason      TEXT         NULL,
    created_at  TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (path_id),
    KEY idx_handoff_abandoned_task (task_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
