package io.devflow.auth.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request body for {@code POST /api/v1/auth/oauth/mobile/exchange}.
 *
 * <p>Trades a single-use {@code OAUTH_MOBILE_HANDOFF} code together with the client's PKCE
 * {@code codeVerifier} for standard DevFlow JWTs ({@link AuthResponse}) without cookies.
 */
public record MobileOAuthExchangeRequest(
        @NotBlank(message = "Handoff code is required")
        @Size(max = 128, message = "Handoff code is malformed")
        String code,

        @NotBlank(message = "Code verifier is required")
        @Size(min = 43, max = 128, message = "Code verifier is malformed")
        String codeVerifier
) {

    @Override
    public String toString() {
        return "MobileOAuthExchangeRequest[code=***, codeVerifier=***]";
    }
}
