-- 安全拦截留痕：输入/输出网关每次 BLOCK 或 REDACT 都落一条。
CREATE TABLE IF NOT EXISTS compliance_intercept (
    id         VARCHAR(64)  NOT NULL,
    direction  VARCHAR(16)  NOT NULL,
    action     VARCHAR(16)  NOT NULL,
    rule       VARCHAR(128) NOT NULL,
    digest     VARCHAR(64)  NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY idx_compliance_intercept_direction (direction, created_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
