-- 历史事件提炼作业队列表（设计稿 4.4.5 写侧）。
-- 任务完成后入队 PENDING，HistoricalExtractionWorker 轮询 claim → 提炼 → embed → 写 Milvus + MySQL。
-- task_id 唯一保证同一任务不会重复入队；事件写入以 evt-<taskId> 幂等。
CREATE TABLE IF NOT EXISTS historical_event_job (
    job_id        VARCHAR(64) NOT NULL,
    task_id       VARCHAR(64) NOT NULL,
    user_id       VARCHAR(64) NOT NULL,
    session_id    VARCHAR(64) NULL,
    status        VARCHAR(16) NOT NULL,
    attempt_count INT         NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMP(6) NOT NULL,
    last_error    TEXT        NULL,
    created_at    TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at    TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (job_id),
    UNIQUE KEY uk_historical_job_task (task_id),
    KEY idx_historical_job_claim (status, next_retry_at, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
