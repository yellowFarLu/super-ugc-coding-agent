-- 模型真实用量与按配置单价计算的成本；非模型事件保持 NULL。
ALTER TABLE trace_event
    ADD COLUMN input_tokens BIGINT NULL,
    ADD COLUMN output_tokens BIGINT NULL,
    ADD COLUMN total_tokens BIGINT NULL,
    ADD COLUMN estimated_cost_yuan DECIMAL(20, 12) NULL;
