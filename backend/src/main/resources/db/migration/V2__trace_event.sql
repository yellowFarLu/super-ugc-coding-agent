-- 全链路埋点事件表：event_id 唯一，保证重试幂等。
CREATE TABLE IF NOT EXISTS trace_event (
    event_id      VARCHAR(64)  NOT NULL,
    trace_id      VARCHAR(64)  NOT NULL,
    session_id    VARCHAR(64)  NOT NULL,
    turn_id       VARCHAR(64)  NOT NULL,
    stage         VARCHAR(32)  NOT NULL,
    method        VARCHAR(64)  NOT NULL,
    input_digest  VARCHAR(128) NULL,
    output_digest VARCHAR(128) NULL,
    duration_ms   BIGINT       NOT NULL DEFAULT 0,
    result        VARCHAR(32)  NOT NULL,
    error_code    VARCHAR(64)  NULL,
    created_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (event_id),
    KEY idx_trace_event_trace (trace_id),
    KEY idx_trace_event_session (session_id),
    KEY idx_trace_event_stage (stage)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
