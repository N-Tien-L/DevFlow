package io.devflow.auth.api;

import java.time.Instant;

/** A short-lived primary sign-in proof. Keep it in memory until it expires or is used. */
public record MfaRequiredResponse(String code, String challenge, Instant expiresAt) implements SignInResponse {

    public static MfaRequiredResponse of(String challenge, Instant expiresAt) {
        return new MfaRequiredResponse("MFA_REQUIRED", challenge, expiresAt);
    }

    @Override
    public String toString() {
        return "MfaRequiredResponse[code=MFA_REQUIRED]";
    }
}
