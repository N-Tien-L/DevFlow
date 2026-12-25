package io.devflow.split.contract.auth;

import java.time.Instant;
import java.util.Objects;

/** Verification-only public key descriptor published by Auth for split JWT validation and rotation. */
public record SplitJwtKeyRecord(
        String keyId,
        String algorithm,
        String publicKeyPem,
        boolean activeForSigning,
        boolean activeForVerification,
        Instant notBefore,
        Instant expiresAt
) {
    public SplitJwtKeyRecord {
        if (keyId == null || keyId.isBlank()) {
            throw new IllegalArgumentException("keyId must not be blank");
        }
        if (algorithm == null || !SplitAuthHeaders.ALLOWED_ASYMMETRIC_ALGORITHMS.contains(algorithm)) {
            throw new IllegalArgumentException("Unsupported split JWT algorithm: " + algorithm);
        }
        if (publicKeyPem == null || publicKeyPem.isBlank()) {
            throw new IllegalArgumentException("publicKeyPem must not be blank");
        }
        Objects.requireNonNull(notBefore, "notBefore must not be null");
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
    }
}
