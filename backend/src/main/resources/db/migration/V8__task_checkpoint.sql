-- 任务检查点：主键 (task_id, step_index) 保证已完成步骤写入幂等。
CREATE TABLE IF NOT EXISTS task_checkpoint (
    task_id      VARCHAR(64) NOT NULL,
    step_index   INT         NOT NULL,
    state        VARCHAR(32) NOT NULL,
    payload_json MEDIUMTEXT  NULL,
    updated_at   TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (task_id, step_index)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
