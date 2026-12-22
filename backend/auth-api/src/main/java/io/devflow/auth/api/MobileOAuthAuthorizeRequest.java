package io.devflow.auth.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request body for {@code POST /api/v1/auth/oauth/mobile/authorize}.
 *
 * <p>Starts a cookie-less native GitHub OAuth 2.0 flow bound by client PKCE {@code S256}.
 * The service validates {@code codeChallengeMethod == "S256"}, {@code codeChallenge} format,
 * {@code state} format, and exact-match {@code redirectUri} allowlisting, returning
 * {@code 400 OAUTH_PKCE_INVALID} when any PKCE or redirect constraint fails.
 */
public record MobileOAuthAuthorizeRequest(
        @NotBlank(message = "Code challenge is required")
        @Size(max = 128, message = "Code challenge is malformed")
        String codeChallenge,

        @NotBlank(message = "Code challenge method is required")
        @Size(max = 16, message = "Code challenge method is malformed")
        String codeChallengeMethod,

        @NotBlank(message = "Redirect URI is required")
        @Size(max = 255, message = "Redirect URI is too long")
        String redirectUri,

        @NotBlank(message = "State is required")
        @Size(max = 128, message = "State is malformed")
        String state
) {

    @Override
    public String toString() {
        return "MobileOAuthAuthorizeRequest[codeChallenge=***, codeChallengeMethod="
                + codeChallengeMethod + ", redirectUri=" + redirectUri + ", state=***]";
    }
}
