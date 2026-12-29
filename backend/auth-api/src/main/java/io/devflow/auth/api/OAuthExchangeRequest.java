package io.devflow.auth.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code POST /api/v1/auth/oauth/exchange}: the single-use handoff code the SPA read from the
 * {@code #code=} fragment after GitHub sign-in. Answered with {@link AuthResponse}.
 */
public record OAuthExchangeRequest(
        @NotBlank(message = "Handoff code is required")
        @Size(max = 128, message = "Handoff code is malformed")
        String code
) {

    @Override
    public String toString() {
        return "OAuthExchangeRequest[code=***]";
    }
}
