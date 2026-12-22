package io.devflow.auth.api;

import jakarta.validation.constraints.Size;

/**
 * Optional request body for idempotent {@code POST /api/v1/auth/logout}.
 *
 * <p>When a validly signed refresh token is supplied, its token family
 * is revoked. Missing, expired, invalid, or already-revoked tokens still return {@code 204}.
 */
public record LogoutRequest(
        @Size(max = 2048, message = "Refresh token is malformed")
        String refreshToken
) {

    @Override
    public String toString() {
        return "LogoutRequest[refreshToken=***]";
    }
}
