-- T-072: Auth-owned MFA state and browser session metadata.
ALTER TABLE refresh_tokens
    ADD COLUMN session_token_version INTEGER CHECK (session_token_version >= 0),
    ADD COLUMN family_started_at TIMESTAMPTZ,
    ADD COLUMN device_label VARCHAR(80);

-- A family can have many refresh rows and outlive its root token. Keep an ownership
-- key for enrollments and step-up proofs without tying them to a particular rotation.
CREATE TABLE auth_session_families (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    family_started_at TIMESTAMPTZ NOT NULL,
    UNIQUE (id, user_id)
);
CREATE INDEX idx_auth_session_families_user ON auth_session_families (user_id);

INSERT INTO auth_session_families (id, user_id, family_started_at)
SELECT family_id, user_id, MIN(created_at)
FROM refresh_tokens
GROUP BY family_id, user_id;

UPDATE refresh_tokens AS token
SET family_started_at = family.family_started_at,
    session_token_version = CASE WHEN owner.token_version = 0 THEN 0 END,
    revoked_at = CASE
        WHEN owner.token_version > 0 AND token.revoked_at IS NULL AND token.expires_at > CURRENT_TIMESTAMP
            THEN CURRENT_TIMESTAMP
        ELSE token.revoked_at
    END
FROM auth_session_families AS family, users AS owner
WHERE token.family_id = family.id AND token.user_id = family.user_id AND token.user_id = owner.id;

ALTER TABLE refresh_tokens
    ALTER COLUMN family_started_at SET NOT NULL,
    ADD CONSTRAINT ck_refresh_family_start CHECK (family_started_at <= created_at),
    ADD CONSTRAINT fk_refresh_family_owner FOREIGN KEY (family_id, user_id)
        REFERENCES auth_session_families (id, user_id);

CREATE INDEX idx_refresh_tokens_owner_version_family ON refresh_tokens
    (user_id, session_token_version, family_started_at DESC, family_id DESC)
    WHERE revoked_at IS NULL;

-- The legacy issuer omits the new columns. Give its writes the stable family start,
-- but only derive an issuing version when the owner has never advanced past zero.
CREATE FUNCTION auth_set_refresh_family_metadata() RETURNS TRIGGER
LANGUAGE plpgsql SET search_path FROM CURRENT
AS $$
DECLARE
    stable_start TIMESTAMPTZ;
BEGIN
    INSERT INTO auth_session_families AS family (id, user_id, family_started_at)
    VALUES (NEW.family_id, NEW.user_id, COALESCE(NEW.family_started_at, NEW.created_at))
    ON CONFLICT (id) DO UPDATE SET id = EXCLUDED.id
        WHERE family.user_id = EXCLUDED.user_id
    RETURNING family.family_started_at INTO stable_start;

    IF NOT FOUND THEN
        RAISE foreign_key_violation USING MESSAGE = 'Refresh family must belong to the token owner';
    END IF;

    NEW.family_started_at := stable_start;
    IF NEW.session_token_version IS NULL AND EXISTS (
        SELECT 1 FROM users WHERE id = NEW.user_id AND token_version = 0
    ) THEN
        NEW.session_token_version := 0;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_refresh_family_metadata
BEFORE INSERT ON refresh_tokens
FOR EACH ROW EXECUTE FUNCTION auth_set_refresh_family_metadata();

CREATE TABLE auth_mfa_factors (
    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    encrypted_seed BYTEA NOT NULL CHECK (octet_length(encrypted_seed) > 0),
    key_id VARCHAR(128) NOT NULL,
    activated_at TIMESTAMPTZ NOT NULL,
    last_accepted_step BIGINT NOT NULL CHECK (last_accepted_step >= 0)
);

CREATE TABLE auth_mfa_enrollments (
    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    id UUID NOT NULL UNIQUE DEFAULT gen_random_uuid(),
    family_id UUID NOT NULL,
    session_token_version INTEGER NOT NULL CHECK (session_token_version >= 0),
    encrypted_seed BYTEA NOT NULL CHECK (octet_length(encrypted_seed) > 0),
    key_id VARCHAR(128) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (family_id, user_id) REFERENCES auth_session_families (id, user_id)
);
CREATE INDEX idx_auth_mfa_enrollments_expiry ON auth_mfa_enrollments (expires_at);
CREATE INDEX idx_auth_mfa_enrollments_family ON auth_mfa_enrollments (family_id);

CREATE TABLE auth_mfa_recovery_codes (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    code_hash VARCHAR(64) NOT NULL CHECK (code_hash ~ '^[0-9a-f]{64}$'),
    issued_at TIMESTAMPTZ NOT NULL,
    used_at TIMESTAMPTZ CHECK (used_at >= issued_at),
    UNIQUE (user_id, code_hash)
);

CREATE TABLE auth_mfa_challenges (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    session_token_version INTEGER NOT NULL CHECK (session_token_version >= 0),
    challenge_hash VARCHAR(64) NOT NULL UNIQUE CHECK (challenge_hash ~ '^[0-9a-f]{64}$'),
    purpose VARCHAR(16) NOT NULL CHECK (purpose = 'SIGN_IN'),
    attempt_count SMALLINT NOT NULL DEFAULT 0 CHECK (attempt_count BETWEEN 0 AND 5),
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ
);
CREATE INDEX idx_auth_mfa_challenges_user ON auth_mfa_challenges (user_id);
CREATE INDEX idx_auth_mfa_challenges_expiry ON auth_mfa_challenges (expires_at);

-- Count admitted verification attempts per owner under the existing user lock.
-- Keep exact timestamps for the rolling window and no challenge FK so replacing
-- or expiring a challenge never resets the owner's budget.
CREATE TABLE auth_mfa_verification_attempts (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    attempted_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_auth_mfa_attempts_user_time ON auth_mfa_verification_attempts (user_id, attempted_at);
CREATE INDEX idx_auth_mfa_attempts_time ON auth_mfa_verification_attempts (attempted_at);

ALTER TABLE oauth_flows
    ADD COLUMN family_id UUID,
    ADD COLUMN session_token_version INTEGER CHECK (session_token_version >= 0),
    DROP CONSTRAINT ck_oauth_flows_intent,
    ADD CONSTRAINT ck_oauth_flows_intent CHECK (intent IN ('LOGIN', 'LINK', 'REAUTH', 'MFA_ENROLLMENT')),
    ADD CONSTRAINT ck_oauth_flows_mfa_binding CHECK (
        (intent = 'MFA_ENROLLMENT' AND family_id IS NOT NULL AND session_token_version IS NOT NULL)
        OR (intent <> 'MFA_ENROLLMENT' AND family_id IS NULL AND session_token_version IS NULL)
    ),
    ADD CONSTRAINT fk_oauth_flows_mfa_family FOREIGN KEY (family_id, user_id)
        REFERENCES auth_session_families (id, user_id);
CREATE INDEX idx_oauth_flows_mfa_family ON oauth_flows (family_id) WHERE family_id IS NOT NULL;

ALTER TABLE verification_tokens
    ADD COLUMN family_id UUID,
    ADD COLUMN session_token_version INTEGER CHECK (session_token_version >= 0),
    DROP CONSTRAINT ck_verification_tokens_type,
    ADD CONSTRAINT ck_verification_tokens_type
        CHECK (type IN ('EMAIL_VERIFICATION', 'PASSWORD_RESET', 'OAUTH_HANDOFF', 'OAUTH_REAUTH', 'OAUTH_MFA_ENROLLMENT')),
    ADD CONSTRAINT ck_verification_tokens_mfa_binding CHECK (
        (type = 'OAUTH_MFA_ENROLLMENT' AND family_id IS NOT NULL AND session_token_version IS NOT NULL)
        OR (type <> 'OAUTH_MFA_ENROLLMENT' AND family_id IS NULL AND session_token_version IS NULL)
    ),
    ADD CONSTRAINT fk_verification_tokens_mfa_family FOREIGN KEY (family_id, user_id)
        REFERENCES auth_session_families (id, user_id);
CREATE INDEX idx_verification_tokens_mfa_family ON verification_tokens (family_id) WHERE family_id IS NOT NULL;
