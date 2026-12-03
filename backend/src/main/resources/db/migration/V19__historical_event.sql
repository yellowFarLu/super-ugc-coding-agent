CREATE TABLE IF NOT EXISTS historical_event (
    event_id          VARCHAR(128) NOT NULL,
    parent_id         VARCHAR(128) NULL,
    user_id           VARCHAR(64)  NOT NULL,
    session_id        VARCHAR(64)  NOT NULL,
    task_id           VARCHAR(64)  NOT NULL,
    project_id        VARCHAR(128) NOT NULL,
    intent            VARCHAR(128) NOT NULL,
    goal              MEDIUMTEXT   NULL,
    decisions         MEDIUMTEXT   NULL,
    execution_summary MEDIUMTEXT   NULL,
    outcome           MEDIUMTEXT   NULL,
    reflection        MEDIUMTEXT   NULL,
    version           BIGINT       NOT NULL,
    sources_json      JSON         NOT NULL,
    is_active         BOOLEAN      NOT NULL DEFAULT TRUE,
    index_status      VARCHAR(32)  NOT NULL,
    created_at        TIMESTAMP(6) NOT NULL,
    updated_at        TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (event_id),
    KEY idx_historical_event_parent (parent_id),
    KEY idx_historical_event_user_active (user_id, is_active),
    KEY idx_historical_event_project (project_id),
    KEY idx_historical_event_session (session_id),
    KEY idx_historical_event_task (task_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS historical_event_job (
    job_id         VARCHAR(64)  NOT NULL,
    task_id        VARCHAR(64)  NOT NULL,
    user_id        VARCHAR(64)  NOT NULL,
    session_id     VARCHAR(64)  NOT NULL,
    project_id     VARCHAR(128) NOT NULL,
    status         VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
    attempts       INT          NOT NULL DEFAULT 0,
    next_retry_at  TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    last_error     MEDIUMTEXT   NULL,
    created_at     TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at     TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (job_id),
    UNIQUE KEY uq_historical_event_job_task (task_id),
    KEY idx_historical_event_job_retry (status, next_retry_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
