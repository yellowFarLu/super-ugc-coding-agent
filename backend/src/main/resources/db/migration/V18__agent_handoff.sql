CREATE TABLE IF NOT EXISTS agent_handoff (
    task_id                  VARCHAR(64)  NOT NULL,
    user_id                  VARCHAR(64)  NOT NULL,
    session_id               VARCHAR(64)  NOT NULL,
    original_request         MEDIUMTEXT   NOT NULL,
    current_goal             MEDIUMTEXT   NULL,
    confirmed_document_version INT        NULL,
    waiting_action           MEDIUMTEXT   NULL,
    unresolved_issues_json   JSON         NOT NULL,
    checkpoint_step          INT          NOT NULL,
    version                  BIGINT       NOT NULL,
    created_at               TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at               TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (task_id),
    KEY idx_agent_handoff_prompt (user_id, session_id, updated_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS agent_handoff_node (
    task_id          VARCHAR(64)  NOT NULL,
    step_id          VARCHAR(64)  NOT NULL,
    ordinal_position INT          NOT NULL,
    summary          MEDIUMTEXT   NULL,
    created_at       TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at       TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (task_id, step_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS agent_handoff_data_ref (
    task_id          VARCHAR(64)  NOT NULL,
    ref_key          VARCHAR(128) NOT NULL,
    ref_type         VARCHAR(32)  NOT NULL,
    ref_value        MEDIUMTEXT   NOT NULL,
    ordinal_position INT          NOT NULL,
    created_at       TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at       TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (task_id, ref_key)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS agent_handoff_abandoned_path (
    task_id          VARCHAR(64)  NOT NULL,
    path_key         VARCHAR(255) NOT NULL,
    reason           MEDIUMTEXT   NOT NULL,
    ordinal_position INT          NOT NULL,
    created_at       TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at       TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (task_id, path_key)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
