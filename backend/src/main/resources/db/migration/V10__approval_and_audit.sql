-- 高风险写操作：审批票据与审计事件。
CREATE TABLE IF NOT EXISTS approval_ticket (
    ticket_id   VARCHAR(64) NOT NULL,
    user_id     VARCHAR(64) NOT NULL,
    tool_name   VARCHAR(64) NOT NULL,
    args_digest VARCHAR(64) NOT NULL,
    status      VARCHAR(16) NOT NULL,
    created_at  TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    approved_at TIMESTAMP(6) NULL,
    PRIMARY KEY (ticket_id),
    KEY idx_approval_user (user_id, status)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS audit_event (
    event_id    VARCHAR(64) NOT NULL,
    ticket_id   VARCHAR(64) NULL,
    user_id     VARCHAR(64) NOT NULL,
    tool_name   VARCHAR(64) NOT NULL,
    action      VARCHAR(32) NOT NULL,
    args_digest VARCHAR(64) NOT NULL,
    result      VARCHAR(32) NOT NULL,
    rule        VARCHAR(64) NOT NULL,
    created_at  TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (event_id),
    KEY idx_audit_user (user_id, created_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
