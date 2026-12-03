CREATE TABLE IF NOT EXISTS agent_session_lock (
    session_id VARCHAR(64) NOT NULL,
    PRIMARY KEY (session_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS agent_task (
    task_id                  VARCHAR(64)  NOT NULL,
    session_id               VARCHAR(64)  NOT NULL,
    user_id                  VARCHAR(64)  NOT NULL,
    source                   VARCHAR(32)  NOT NULL,
    original_request         MEDIUMTEXT   NOT NULL,
    state                    VARCHAR(32)  NOT NULL,
    wait_reason              VARCHAR(32)  NULL,
    current_step             INT          NOT NULL DEFAULT 0,
    current_document_version INT          NULL,
    active_session_id        VARCHAR(64)  NULL,
    created_at               TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at               TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    completed_at             TIMESTAMP(6) NULL,
    PRIMARY KEY (task_id),
    UNIQUE KEY uq_agent_task_active_session (active_session_id),
    KEY idx_agent_task_session (session_id),
    KEY idx_agent_task_user (user_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS agent_task_document (
    task_id          VARCHAR(64)  NOT NULL,
    document_version INT          NOT NULL,
    markdown         MEDIUMTEXT   NOT NULL,
    sources_json     JSON         NOT NULL,
    assumptions_json JSON         NOT NULL,
    content_hash     VARCHAR(128) NOT NULL,
    confirmed_by     VARCHAR(64)  NULL,
    confirmed_at     TIMESTAMP(6) NULL,
    created_at       TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (task_id, document_version)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS agent_task_event (
    event_id         VARCHAR(64)  NOT NULL,
    seq              BIGINT       NOT NULL AUTO_INCREMENT,
    task_id          VARCHAR(64)  NOT NULL,
    step_id          VARCHAR(64)  NULL,
    document_version INT          NULL,
    trace_id         VARCHAR(64)  NULL,
    turn_id          VARCHAR(64)  NULL,
    type             VARCHAR(64)  NOT NULL,
    duration_ms      BIGINT       NOT NULL DEFAULT 0,
    status           VARCHAR(32)  NOT NULL,
    error_code       VARCHAR(64)  NULL,
    metadata         JSON         NULL,
    created_at       TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (event_id),
    UNIQUE KEY uq_agent_task_event_seq (seq),
    KEY idx_agent_task_event_task (task_id, seq),
    KEY idx_agent_task_event_trace (trace_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
