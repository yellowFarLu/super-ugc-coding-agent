-- 个人模板：owner/visibility/version 均落库；编辑生成新版本号，装配时按归属或公开可见性解析。
CREATE TABLE IF NOT EXISTS personal_template (
    id                      VARCHAR(64)  NOT NULL,
    owner_user_id           VARCHAR(64)  NOT NULL,
    name                    VARCHAR(128) NOT NULL,
    description             VARCHAR(512) NOT NULL,
    target_file             VARCHAR(255) NOT NULL,
    body                    MEDIUMTEXT   NOT NULL,
    params_json             MEDIUMTEXT   NOT NULL,
    declared_variables_json MEDIUMTEXT   NOT NULL,
    visibility              VARCHAR(16)  NOT NULL DEFAULT 'PRIVATE',
    version                 INT          NOT NULL DEFAULT 1,
    status                  VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    created_at              TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at              TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY idx_personal_template_owner (owner_user_id, status, updated_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
