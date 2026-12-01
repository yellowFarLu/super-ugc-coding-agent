-- 历史事件（长期记忆三，设计稿 4.4.5）：MySQL 存事件元数据，向量存 Milvus，milvus_id 关联两者。
-- is_active=false 软删除，删除后不再进入召回；按 userId 隔离。

CREATE TABLE IF NOT EXISTS historical_event (
    event_id        VARCHAR(64)  NOT NULL,
    user_id         VARCHAR(64)  NOT NULL,
    session_id      VARCHAR(64)  NULL,
    task_id         VARCHAR(64)  NULL,
    intent          TEXT         NULL,
    summary         TEXT         NOT NULL,
    event_type      VARCHAR(32)  NULL,
    milvus_id       BIGINT       NULL,
    embedding_model VARCHAR(64)  NULL,
    is_active       TINYINT(1)   NOT NULL DEFAULT 1,
    created_at      TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at      TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (event_id),
    KEY idx_historical_user (user_id, is_active, created_at),
    KEY idx_historical_session (session_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
