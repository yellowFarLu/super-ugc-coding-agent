-- 会话与消息：删除为软删（status=DELETED），列表只返回 ACTIVE。
CREATE TABLE IF NOT EXISTS chat_session (
    session_id VARCHAR(64)  NOT NULL,
    user_id    VARCHAR(64)  NOT NULL,
    title      VARCHAR(255) NOT NULL,
    status     VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (session_id),
    KEY idx_chat_session_user (user_id, status, updated_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS session_message (
    message_id VARCHAR(64) NOT NULL,
    session_id VARCHAR(64) NOT NULL,
    role       VARCHAR(16) NOT NULL,
    content    MEDIUMTEXT  NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (message_id),
    KEY idx_session_message_session (session_id, created_at),
    KEY idx_session_message_content (content(191))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
