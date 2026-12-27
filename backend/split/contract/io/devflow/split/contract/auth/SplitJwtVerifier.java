package io.devflow.split.contract.auth;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Frozen split JWT signing and verification-only public-key rotation SPI (design.md §5).
 *
 * <p>Signing keys stay inside service-auth. Gateway and services verify with public keys only,
 * pinning algorithm, issuer, audience, token type, {@code kid}, and required {@code sid}.
 */
public interface SplitJwtVerifier {

    String issueAccessToken(UUID userId, String email, int tokenVersion, UUID sessionId, Instant now);

    SplitJwtVerificationResult verifyAccessToken(String rawToken, Instant now);

    void rotateSigningKey(String newKeyId);

    void revokeVerificationKey(String keyId);

    List<SplitJwtKeyRecord> publicVerificationKeys();
}
