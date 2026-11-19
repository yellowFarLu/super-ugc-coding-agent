-- 澄清次数：按会话累计，单任务最多 2 次，超限走兜底。
CREATE TABLE IF NOT EXISTS clarify_attempt (
    session_id VARCHAR(64) NOT NULL,
    attempts   INT         NOT NULL DEFAULT 0,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (session_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
