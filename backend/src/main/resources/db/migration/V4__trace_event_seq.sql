-- 事件写入顺序号：TIMESTAMP 默认秒级精度无法稳定排序同一秒内的事件。
ALTER TABLE trace_event
    ADD COLUMN seq BIGINT NOT NULL AUTO_INCREMENT,
    ADD UNIQUE KEY uk_trace_event_seq (seq);
