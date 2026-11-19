-- 评测用例表：input_hash 唯一，重复导入幂等。
CREATE TABLE IF NOT EXISTS eval_case (
    case_id       VARCHAR(36)  NOT NULL,
    input_text    MEDIUMTEXT   NOT NULL,
    input_hash    CHAR(64)     NOT NULL,
    expected_text MEDIUMTEXT   NOT NULL,
    golden_docs   TEXT         NULL,
    category      VARCHAR(32)  NOT NULL,
    created_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (case_id),
    UNIQUE KEY uk_eval_case_input_hash (input_hash),
    KEY idx_eval_case_category (category)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
