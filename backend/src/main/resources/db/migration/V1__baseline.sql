-- 基线元数据表：记录部署/迁移相关键值，供运维与健康检查读取。
CREATE TABLE IF NOT EXISTS assistant_metadata (
    meta_key   VARCHAR(128)  NOT NULL,
    meta_value VARCHAR(1024) NOT NULL,
    updated_at TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (meta_key)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
