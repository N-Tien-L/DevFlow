package io.devflow.split.auth;

import static io.devflow.split.contract.auth.SplitJwtVerificationResult.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.devflow.split.contract.auth.SplitJwtVerificationResult;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class AsymmetricSplitJwtVerifierTest {
    private static final Instant NOW = Instant.parse("2026-12-25T04:05:06Z");
    private static final String KID = "initial-key";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();

    private final UUID userId = UUID.randomUUID();
    private final UUID sessionId = UUID.randomUUID();
    private KeyPair keyPair;
    private AsymmetricSplitJwtVerifier verifier;

    @BeforeEach
    void setUp() throws Exception {
        keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        verifier = new AsymmetricSplitJwtVerifier(Clock.fixed(NOW, ZoneOffset.UTC), KID, keyPair);
    }

    @Test
    void rotationDiscardsOldSignerAndKeepsItsPublicKeyUntilRevocation() {
        String originalToken = issue();
        verifier.rotateSigningKey("next-key");
        assertThat(verifier.verifyAccessToken(issue(), NOW).claims().keyId()).isEqualTo("next-key");
        assertThat(verifier.verifyAccessToken(originalToken, NOW).claims().sessionId()).isEqualTo(sessionId);
        assertThat(verifier.publicVerificationKeys()).hasSize(2).allSatisfy(key ->
                assertThat(key.publicKeyPem()).startsWith("-----BEGIN PUBLIC KEY-----"));
        assertThat(verifier.publicVerificationKeys()).filteredOn(key -> key.keyId().equals(KID))
                .singleElement().satisfies(key -> {
                    assertThat(key.activeForSigning()).isFalse();
                    assertThat(key.activeForVerification()).isTrue();
                });

        verifier.revokeVerificationKey(KID);
        assertDenied(verifier.verifyAccessToken(originalToken, NOW), CODE_UNKNOWN_KEY);
        assertThat(verifier.publicVerificationKeys()).filteredOn(key -> key.keyId().equals(KID))
                .singleElement().satisfies(key -> assertThat(key.activeForVerification()).isFalse());
        assertThatThrownBy(() -> verifier.rotateSigningKey(KID)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void revokingCurrentKeyStopsIssuanceUntilRotation() {
        verifier.revokeVerificationKey(KID);
        assertThatThrownBy(this::issue).isInstanceOf(IllegalStateException.class);
        verifier.rotateSigningKey("next-key");
        assertThat(verifier.verifyAccessToken(issue(), NOW).valid()).isTrue();
    }

    @Test
    void rejectsUnknownKeyEvenWhenSignatureWasMadeByAKnownKey() throws Exception {
        assertDenied(verifier.verifyAccessToken(signed(header("EdDSA", "unknown"), claims()), NOW), CODE_UNKNOWN_KEY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"HS256", "none", "ES256", "RS256"})
    void rejectsAlgorithmsOtherThanTheConfiguredEdDsa(String alg) throws Exception {
        assertDenied(verifier.verifyAccessToken(signed(header(alg, KID), claims()), NOW), CODE_UNSUPPORTED_ALGORITHM);
    }

    @ParameterizedTest
    @CsvSource({"iss, another-issuer", "aud, another-audience", "type, refresh", "sid, malformed"})
    void rejectsIncorrectClaimsEvenWithValidSignature(String claim, String value) throws Exception {
        assertDenied(verifier.verifyAccessToken(signed(header("EdDSA", KID), claims().put(claim, value)), NOW),
                CODE_INVALID_TOKEN);
    }

    @Test
    void rejectsExpiredTokenAtExactExpiry() {
        String token = issue();
        Instant expiry = verifier.verifyAccessToken(token, NOW).claims().expiresAt();
        assertDenied(verifier.verifyAccessToken(token, expiry), CODE_TOKEN_EXPIRED);
    }

    @Test
    void rejectsSignedLegacyTokenWithoutSessionId() {
        assertDenied(verifier.verifyAccessToken(verifier.issueAccessToken(userId, null, 0, null, NOW), NOW),
                CODE_MISSING_SESSION_ID);
    }

    @Test
    void rejectsPayloadChangesBeforeReadingClaims() throws Exception {
        String[] token = issue().split("\\.");
        String forged = token[0] + "." + BASE64.encodeToString(JSON.writeValueAsBytes(claims())) + "." + token[2];
        assertDenied(verifier.verifyAccessToken(forged, NOW), CODE_INVALID_TOKEN);
    }

    private static void assertDenied(SplitJwtVerificationResult result, String code) {
        assertThat(result.valid()).isFalse();
        assertThat(result.httpStatus()).isEqualTo(401);
        assertThat(result.problemCode()).isEqualTo(code);
        assertThat(result.claims()).isNull();
    }

    private String issue() {
        return verifier.issueAccessToken(userId, "member@example.test", 2, sessionId, NOW);
    }

    private ObjectNode claims() {
        return JSON.createObjectNode()
                .put("sub", UUID.randomUUID().toString())
                .put("iss", "devflow-split-auth")
                .put("aud", "devflow-split-api")
                .put("type", "access")
                .put("iat", NOW.getEpochSecond())
                .put("exp", NOW.plusSeconds(60).getEpochSecond())
                .put("sid", sessionId.toString())
                .put("jti", UUID.randomUUID().toString())
                .put("tv", 2);
    }

    private static ObjectNode header(String alg, String kid) {
        return JSON.createObjectNode().put("alg", alg).put("kid", kid);
    }

    private String signed(ObjectNode header, ObjectNode claims) throws Exception {
        String input = BASE64.encodeToString(JSON.writeValueAsBytes(header)) + "."
                + BASE64.encodeToString(JSON.writeValueAsBytes(claims));
        Signature signature = Signature.getInstance("Ed25519");
        signature.initSign(keyPair.getPrivate());
        signature.update(input.getBytes(StandardCharsets.US_ASCII));
        return input + "." + BASE64.encodeToString(signature.sign());
    }
}
