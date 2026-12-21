ALTER TABLE coupon_reward_outbox_events
    MODIFY status ENUM ('DEAD', 'FAILED', 'PENDING', 'PROCESSED', 'RESOLVED') NOT NULL,
    ADD COLUMN dead_at DATETIME(6) NULL,
    ADD COLUMN dead_notified_at DATETIME(6) NULL,
    ADD COLUMN manual_retry_count INT NOT NULL DEFAULT 0,
    ADD COLUMN last_manual_retry_at DATETIME(6) NULL,
    ADD COLUMN last_manual_retry_by BIGINT NULL,
    ADD COLUMN resolved_at DATETIME(6) NULL,
    ADD COLUMN resolved_by BIGINT NULL,
    ADD COLUMN resolve_note VARCHAR(500) NULL,
    ADD INDEX idx_coupon_reward_outbox_status_notified (status, dead_notified_at, id),
    ADD INDEX idx_coupon_reward_outbox_status_type_id (status, event_type, id);

UPDATE coupon_reward_outbox_events
SET dead_at = updated_at
WHERE status = 'DEAD';
