ALTER TABLE compliance_intercept
    ADD COLUMN session_id VARCHAR(64) NULL,
    ADD COLUMN user_id VARCHAR(64) NULL,
    ADD COLUMN content MEDIUMTEXT NULL;
