package io.devflow.auth.internal.security;

import java.time.Instant;
import java.util.UUID;

/** Token format selected by the Auth runtime. Session lifecycle stays in AuthService. */
public interface SessionTokenCodec {

    record RefreshClaims(UUID userId, UUID jti, int version) {}

    String generateAccessToken(UUID userId, String email, int tokenVersion, UUID familyId);

    String generateRefreshToken(UUID userId, String email, int tokenVersion, UUID jti,
                                Instant issuedAt, Instant expiresAt);

    RefreshClaims parseRefresh(String token);
}
