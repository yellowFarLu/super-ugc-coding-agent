-- 用户消息可携带一张图片（data: URL）。历史回放时需要在气泡里还原附件。
ALTER TABLE session_message
    ADD COLUMN image_data MEDIUMTEXT NULL AFTER content;
