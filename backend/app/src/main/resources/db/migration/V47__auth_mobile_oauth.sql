-- 1. Extend oauth_flows for WEB vs MOBILE PKCE S256 authorization flows.
-- Separate ALTER statements keep PostgreSQL and H2 MODE=PostgreSQL compatible.
ALTER TABLE oauth_flows
    ADD COLUMN client_type VARCHAR(16) NOT NULL DEFAULT 'WEB';

ALTER TABLE oauth_flows
    ADD COLUMN pkce_code_challenge VARCHAR(128);

ALTER TABLE oauth_flows
    ADD COLUMN mobile_redirect_uri VARCHAR(255);

ALTER TABLE oauth_flows
    ADD COLUMN client_state VARCHAR(128);

ALTER TABLE oauth_flows
    ADD CONSTRAINT ck_oauth_flows_client_type CHECK (client_type IN ('WEB', 'MOBILE'));

ALTER TABLE oauth_flows
    ADD CONSTRAINT ck_oauth_flows_mobile_fields CHECK (
        (client_type = 'WEB'
            AND pkce_code_challenge IS NULL
            AND mobile_redirect_uri IS NULL
            AND client_state IS NULL)
        OR (client_type = 'MOBILE'
            AND intent = 'LOGIN'
            AND pkce_code_challenge IS NOT NULL
            AND mobile_redirect_uri IS NOT NULL
            AND client_state IS NOT NULL)
    );

-- 2. Isolate mobile PKCE handoff codes from cookie-bound web handoff codes.
ALTER TABLE verification_tokens DROP CONSTRAINT ck_verification_tokens_type;
ALTER TABLE verification_tokens ADD CONSTRAINT ck_verification_tokens_type
    CHECK (type IN ('EMAIL_VERIFICATION', 'PASSWORD_RESET', 'OAUTH_HANDOFF', 'OAUTH_MOBILE_HANDOFF', 'OAUTH_REAUTH', 'OAUTH_MFA_ENROLLMENT'));
