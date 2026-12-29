package io.devflow.auth.internal.entity;

/**
 * Purpose of a {@link VerificationTokenEntity}. Keep in sync with the {@code ck_verification_tokens_type}
 * DB check constraint.
 */
public enum VerificationTokenType {
    EMAIL_VERIFICATION,
    PASSWORD_RESET,
    /** Single-use code the SPA trades for DevFlow JWTs after GitHub sign-in (60 s, T-049). */
    OAUTH_HANDOFF,
    /** Single-use PKCE-bound code native mobile clients trade for DevFlow JWTs (60 s, M-003). */
    OAUTH_MOBILE_HANDOFF,
    /** Single-use grant proving a fresh GitHub round trip with the linked account (5 min, T-049). */
    OAUTH_REAUTH,
    OAUTH_MFA_ENROLLMENT
}
