-- M-022: native mobile GitHub LINK and REAUTH flows (auth module owns these tables).

-- 1. MOBILE flows may now carry LINK and REAUTH. MFA_ENROLLMENT stays browser-only: its proof is an HttpOnly cookie.
ALTER TABLE oauth_flows DROP CONSTRAINT ck_oauth_flows_mobile_fields;
ALTER TABLE oauth_flows
    ADD CONSTRAINT ck_oauth_flows_mobile_fields CHECK (
        (client_type = 'WEB'
            AND pkce_code_challenge IS NULL
            AND mobile_redirect_uri IS NULL
            AND client_state IS NULL)
        OR (client_type = 'MOBILE'
            AND intent IN ('LOGIN', 'LINK', 'REAUTH')
            AND pkce_code_challenge IS NOT NULL
            AND mobile_redirect_uri IS NOT NULL
            AND client_state IS NOT NULL)
    );

-- 2. GitHub identities proven by a mobile callback but not yet confirmed by the app that started the flow.
-- Without a browser cookie the callback cannot tell who finished it, so nothing is linked until the same signed-in
-- user presents the code and the PKCE verifier. Rows live 60 seconds and are deleted when used.
CREATE TABLE oauth_mobile_completions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    intent VARCHAR(16) NOT NULL,
    completion_hash VARCHAR(64) NOT NULL,
    provider_user_id BIGINT NOT NULL,
    provider_login VARCHAR(255) NOT NULL,
    avatar_url VARCHAR(2048),
    verified_emails TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_oauth_mobile_completions_hash UNIQUE (completion_hash),
    CONSTRAINT fk_oauth_mobile_completions_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT ck_oauth_mobile_completions_intent CHECK (intent IN ('LINK', 'REAUTH'))
);

CREATE INDEX idx_oauth_mobile_completions_expires_at ON oauth_mobile_completions(expires_at);
CREATE INDEX idx_oauth_mobile_completions_user_id ON oauth_mobile_completions(user_id);
