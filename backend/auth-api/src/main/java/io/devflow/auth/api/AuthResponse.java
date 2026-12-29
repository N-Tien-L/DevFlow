package io.devflow.auth.api;

/**
 * Response payload returned upon successful authentication (login, registration, or token refresh).
 */
public record AuthResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        long expiresIn,
        UserSummary user
) implements SignInResponse {
    @Override
    public String toString() {
        return "AuthResponse[credentials=redacted]";
    }

    public static AuthResponse of(String accessToken, String refreshToken, long expiresIn, UserSummary user) {
        return new AuthResponse(accessToken, refreshToken, "Bearer", expiresIn, user);
    }
}
