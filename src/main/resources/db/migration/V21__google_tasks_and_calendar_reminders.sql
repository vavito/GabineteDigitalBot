ALTER TABLE telegram_scheduled_notifications
    DROP CONSTRAINT IF EXISTS telegram_scheduled_notifications_source_type_check;

ALTER TABLE telegram_scheduled_notifications
    ALTER COLUMN source_type TYPE VARCHAR(20);

ALTER TABLE telegram_scheduled_notifications
    ADD CONSTRAINT telegram_scheduled_notifications_source_type_check
        CHECK (source_type IN ('REMINDER', 'SUMMARY', 'CALENDAR_EVENT'));
