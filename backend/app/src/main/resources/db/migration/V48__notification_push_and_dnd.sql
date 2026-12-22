-- M-003: Mobile Expo Push device tokens, Quiet Hours / DND preference columns,
-- and WORKSPACE mute scope on notification_mutes.
-- Owned by the notification module.

-- 1. Registered Expo Push API device tokens (user-scoped, cascaded on account deletion).
CREATE TABLE notification_device_tokens (
    id           UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id      UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token        VARCHAR(255) NOT NULL,
    platform     VARCHAR(16)  NOT NULL,
    device_name  VARCHAR(120) NOT NULL DEFAULT 'Mobile device',
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_seen_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    revoked_at   TIMESTAMPTZ,
    CONSTRAINT uq_notification_device_tokens_user_token UNIQUE (user_id, token),
    CONSTRAINT ck_notification_device_tokens_platform CHECK (platform IN ('IOS', 'ANDROID'))
);

CREATE INDEX idx_notification_device_tokens_user_active
    ON notification_device_tokens (user_id)
    WHERE revoked_at IS NULL;

-- Supports revoking another account's active row when a physical device switches users.
CREATE INDEX idx_notification_device_tokens_token_active
    ON notification_device_tokens (token)
    WHERE revoked_at IS NULL;

CREATE INDEX idx_notification_device_tokens_revoked_at
    ON notification_device_tokens (revoked_at)
    WHERE revoked_at IS NOT NULL;

-- 2. Push & Quiet Hours / Snooze columns on notification_preferences.
-- Every NOT NULL column carries a SQL default for seamless backward compatibility.
ALTER TABLE notification_preferences
    ADD COLUMN push_enabled BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE notification_preferences
    ADD COLUMN quiet_hours_enabled BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE notification_preferences
    ADD COLUMN quiet_hours_start TIME NOT NULL DEFAULT '22:00';

ALTER TABLE notification_preferences
    ADD COLUMN quiet_hours_end TIME NOT NULL DEFAULT '07:00';

ALTER TABLE notification_preferences
    ADD COLUMN critical_bypass_enabled BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE notification_preferences
    ADD COLUMN snooze_until TIMESTAMPTZ;

-- 3. Extend notification_mutes.scope CHECK constraint to support WORKSPACE alongside BOARD and TASK.
-- V39 created an unnamed inline CHECK constraint, so locate and drop it dynamically via pg_constraint.
DO $$
DECLARE
    constraint_name TEXT;
BEGIN
    SELECT conname INTO constraint_name
    FROM pg_constraint
    WHERE conrelid = 'notification_mutes'::regclass
      AND contype = 'c'
      AND pg_get_constraintdef(oid) LIKE '%scope%';
    IF constraint_name IS NOT NULL THEN
        EXECUTE format('ALTER TABLE notification_mutes DROP CONSTRAINT %I', constraint_name);
    END IF;
END $$;

ALTER TABLE notification_mutes
    ADD CONSTRAINT ck_notification_mutes_scope CHECK (scope IN ('WORKSPACE', 'BOARD', 'TASK'));

CREATE INDEX idx_notification_mutes_user_created
    ON notification_mutes (user_id, created_at DESC);
