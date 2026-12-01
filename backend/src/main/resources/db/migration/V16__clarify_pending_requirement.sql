ALTER TABLE clarify_attempt
    ADD COLUMN pending_message TEXT NULL AFTER attempts;
