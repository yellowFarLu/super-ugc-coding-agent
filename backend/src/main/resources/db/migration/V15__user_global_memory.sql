CREATE TABLE IF NOT EXISTS user_memory_settings (
    user_id      VARCHAR(64) NOT NULL,
    auto_enabled BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at   TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS user_memory (
    memory_id         VARCHAR(64)  NOT NULL,
    user_id           VARCHAR(64)  NOT NULL,
    category          VARCHAR(32)  NOT NULL,
    name              VARCHAR(128) NOT NULL,
    content           TEXT         NOT NULL,
    source            VARCHAR(16)  NOT NULL,
    source_session_id VARCHAR(64)  NULL,
    created_at        TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at        TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (memory_id),
    UNIQUE KEY uk_user_memory_identity (user_id, category, name),
    KEY idx_user_memory_prompt (user_id, source, updated_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS memory_extraction_job (
    job_id            VARCHAR(64) NOT NULL,
    user_id           VARCHAR(64) NOT NULL,
    session_id        VARCHAR(64) NOT NULL,
    turn_id           VARCHAR(64) NOT NULL,
    user_message      MEDIUMTEXT  NULL,
    assistant_message MEDIUMTEXT  NULL,
    status            VARCHAR(16) NOT NULL,
    attempt_count     INT         NOT NULL DEFAULT 0,
    next_retry_at     TIMESTAMP(6) NOT NULL,
    last_error        TEXT        NULL,
    created_at        TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at        TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (job_id),
    UNIQUE KEY uk_memory_extraction_turn (session_id, turn_id),
    KEY idx_memory_extraction_claim (status, next_retry_at, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
