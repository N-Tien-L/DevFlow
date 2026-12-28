ALTER TABLE notification_preferences
    ADD COLUMN email_language VARCHAR(2) NOT NULL DEFAULT 'vi',
    ADD CONSTRAINT ck_notification_preferences_email_language CHECK (email_language IN ('vi', 'en'));
