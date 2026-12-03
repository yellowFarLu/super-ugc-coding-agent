ALTER TABLE agent_task
    ADD COLUMN execution_owner VARCHAR(64) NULL,
    ADD COLUMN execution_lease_expires_at TIMESTAMP(6) NULL,
    ADD COLUMN execution_version BIGINT NOT NULL DEFAULT 0;

CREATE TABLE IF NOT EXISTS agent_write_step (
    task_id           VARCHAR(64)  NOT NULL,
    step_index        INT          NOT NULL,
    tool_name         VARCHAR(128) NOT NULL,
    state             VARCHAR(32)  NOT NULL,
    execution_version BIGINT       NOT NULL,
    created_at        TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    completed_at      TIMESTAMP(6) NULL,
    PRIMARY KEY (task_id, step_index),
    KEY idx_agent_write_step_state (state)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
