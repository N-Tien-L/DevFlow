package io.devflow.auth.api;

/** What a native mobile GitHub round trip is for ({@code POST /api/v1/auth/oauth/mobile/authorize}). */
public enum MobileOAuthIntent {
    /** Sign in or sign up. Public. */
    LOGIN,
    /** Link a GitHub account to the signed-in user. Needs an access token. */
    LINK,
    /** Prove control of the linked GitHub account again (password-less accounts). Needs an access token. */
    REAUTH
}
