-- DevFlow T-049: GitHub sign-in and verified GitHub identity linking (auth module owns these tables).
-- Architecture Spec: docs/ARCHITECTURE.md Section 9, docs/DATABASE_DESIGN.md Section 3.1

-- 1. Accounts created through GitHub have no password until the owner sets one with forgot-password.
ALTER TABLE users ALTER COLUMN password_hash DROP NOT NULL;

-- 2. External identities. Provider-generic, but only GitHub is accepted today.
-- One identity per (provider, provider user) and at most one identity per provider for a user.
CREATE TABLE user_identities (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    provider VARCHAR(16) NOT NULL,
    provider_user_id VARCHAR(64) NOT NULL,
    provider_login VARCHAR(64),
    linked_at TIMESTAMPTZ NOT NULL,
    last_sign_in_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_user_identities_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT ck_user_identities_provider CHECK (provider IN ('GITHUB')),
    CONSTRAINT uq_user_identities_provider_user UNIQUE (provider, provider_user_id),
    CONSTRAINT uq_user_identities_user_provider UNIQUE (user_id, provider)
);

-- Verified emails reported by the provider at the last sign-in or link (normalised lower case).
-- Replaced as a whole on every sign-in; used only to match workspace invitations.
CREATE TABLE user_identity_emails (
    identity_id UUID NOT NULL,
    email VARCHAR(255) NOT NULL,
    CONSTRAINT pk_user_identity_emails PRIMARY KEY (identity_id, email),
    CONSTRAINT fk_user_identity_emails_identity
        FOREIGN KEY (identity_id) REFERENCES user_identities(id) ON DELETE CASCADE
);

-- 3. In-flight OAuth authorization requests. Single use (consumed_at) and short lived (expires_at).
-- Only digests of state and of the browser-binding nonce are stored; the PKCE verifier is kept until the
-- flow is consumed because GitHub needs it at code exchange.
CREATE TABLE oauth_flows (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    state_hash VARCHAR(64) NOT NULL,
    binding_hash VARCHAR(64) NOT NULL,
    intent VARCHAR(16) NOT NULL,
    user_id UUID,
    code_verifier VARCHAR(128) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_oauth_flows_state_hash UNIQUE (state_hash),
    CONSTRAINT fk_oauth_flows_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT ck_oauth_flows_intent CHECK (intent IN ('LOGIN', 'LINK', 'REAUTH')),
    CONSTRAINT ck_oauth_flows_user CHECK ((intent = 'LOGIN') = (user_id IS NULL))
);

CREATE INDEX idx_oauth_flows_expires_at ON oauth_flows(expires_at);
-- Backs the ON DELETE CASCADE from users (account deletion, unverified-account cleanup).
CREATE INDEX idx_oauth_flows_user_id ON oauth_flows(user_id) WHERE user_id IS NOT NULL;

-- 4. Handoff codes (SPA token exchange) and GitHub re-authentication grants reuse verification_tokens.
ALTER TABLE verification_tokens DROP CONSTRAINT ck_verification_tokens_type;
ALTER TABLE verification_tokens ADD CONSTRAINT ck_verification_tokens_type
    CHECK (type IN ('EMAIL_VERIFICATION', 'PASSWORD_RESET', 'OAUTH_HANDOFF', 'OAUTH_REAUTH'));
