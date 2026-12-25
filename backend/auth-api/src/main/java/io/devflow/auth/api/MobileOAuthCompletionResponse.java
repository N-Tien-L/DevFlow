package io.devflow.auth.api;

/**
 * Response of {@code POST /api/v1/auth/oauth/mobile/complete}.
 *
 * @param reauthToken      REAUTH only: the single-use grant accepted by {@code DELETE /api/v1/auth/me}
 * @param expiresInSeconds REAUTH only: lifetime of {@code reauthToken}
 */
public record MobileOAuthCompletionResponse(MobileOAuthIntent intent, String reauthToken, Long expiresInSeconds) {

    @Override
    public String toString() {
        return "MobileOAuthCompletionResponse[intent=" + intent + ", reauthToken=***]";
    }
}
