package io.devflow.split.contract.auth;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Verified claims parsed from a split asymmetric access JWT. */
public record SplitJwtClaims(
        UUID userId,
        String email,
        String issuer,
        String audience,
        String tokenType,
        int tokenVersion,
        UUID sessionId,
        UUID jti,
        String keyId,
        String algorithm,
        Instant issuedAt,
        Instant expiresAt
) {
    public SplitJwtClaims {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(issuer, "issuer must not be null");
        Objects.requireNonNull(audience, "audience must not be null");
        Objects.requireNonNull(tokenType, "tokenType must not be null");
        Objects.requireNonNull(keyId, "keyId must not be null");
        Objects.requireNonNull(algorithm, "algorithm must not be null");
        Objects.requireNonNull(issuedAt, "issuedAt must not be null");
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
    }
}
