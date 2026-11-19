-- 快照与写入记录：快照只增不改，回滚生成新快照。
CREATE TABLE IF NOT EXISTS snapshot (
    snapshot_id       VARCHAR(36)  NOT NULL,
    project_id        VARCHAR(64)  NOT NULL,
    version           BIGINT       NOT NULL,
    before_code       MEDIUMTEXT   NOT NULL,
    after_code        MEDIUMTEXT   NOT NULL,
    variables_json    TEXT         NULL,
    assets_json       TEXT         NULL,
    source_session_id VARCHAR(64)  NULL,
    trace_id          VARCHAR(64)  NULL,
    reverted_from     VARCHAR(36)  NULL,
    created_at        TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (snapshot_id),
    UNIQUE KEY uk_snapshot_project_version (project_id, version)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS apply_record (
    apply_record_id VARCHAR(36)  NOT NULL,
    user_id         VARCHAR(64)  NOT NULL,
    session_id      VARCHAR(64)  NOT NULL,
    turn_id         VARCHAR(64)  NOT NULL,
    project_id      VARCHAR(64)  NOT NULL,
    target_file     VARCHAR(255) NOT NULL,
    status          VARCHAR(16)  NOT NULL,
    conflict_json   TEXT         NULL,
    snapshot_id     VARCHAR(36)  NULL,
    created_at      TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (apply_record_id),
    KEY idx_apply_record_session (session_id),
    KEY idx_apply_record_project (project_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
