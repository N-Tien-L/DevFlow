package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.auth.AuthDecisionRequest;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.AuthDecisionStatus;
import io.devflow.split.contract.auth.CredentialKind;
import io.devflow.split.contract.auth.InternalAuthDecisionService;
import io.devflow.split.contract.auth.InternalCallerOperation;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import io.devflow.split.contract.auth.SplitJwtVerificationResult;
import io.devflow.split.contract.auth.SplitJwtVerifier;
import io.devflow.split.contract.route.RouteTransport;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.ServiceLoader;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * FROZEN ACCEPTANCE TEST (T-085 D3 — Tasks 5.1 / 5.2).
 * Locked by SHA-256 manifest before Wave 1 dispatch. DO NOT MODIFY.
 */
class FrozenAuthDecisionAndJwtAcceptanceTest {

    private static SplitJwtVerifier loadJwtVerifier() {
        return ServiceLoader.load(SplitJwtVerifier.class)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "SplitJwtVerifier SPI provider must be registered in service-auth"));
    }

    private static InternalAuthDecisionService loadDecisionService() {
        return ServiceLoader.load(InternalAuthDecisionService.class)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "InternalAuthDecisionService SPI provider must be registered in service-auth"));
    }

    @Test
    void givenAsymmetricSplitJwt_whenRotatingAndRevokingKeys_thenPinsClaimsAndRejectsUnknownOrSymmetricKeys() {
        // Given
        SplitJwtVerifier verifier = loadJwtVerifier();
        Instant now = Instant.now();
        UUID userId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();

        // When
        String tokenBeforeRotation = verifier.issueAccessToken(userId, "owner@demo.local", 1, sessionId, now);
        SplitJwtVerificationResult verifiedBefore = verifier.verifyAccessToken(tokenBeforeRotation, now);
        String originalKid = verifiedBefore.claims() == null ? null : verifiedBefore.claims().keyId();

        verifier.rotateSigningKey("split-key-" + UUID.randomUUID().toString().substring(0, 8));
        SplitJwtVerificationResult stillValidAfterRotation = verifier.verifyAccessToken(tokenBeforeRotation, now);

        verifier.revokeVerificationKey(originalKid);
        SplitJwtVerificationResult rejectedAfterKeyRevoke = verifier.verifyAccessToken(tokenBeforeRotation, now);

        String forgedHs256Header = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"HS256\",\"kid\":\"unknown\"}".getBytes(StandardCharsets.UTF_8));
        String forgedPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"sub\":\"00000000-0000-0000-0000-000000000001\",\"type\":\"access\"}"
                        .getBytes(StandardCharsets.UTF_8));
        SplitJwtVerificationResult forgedHs256 = verifier.verifyAccessToken(
                forgedHs256Header + "." + forgedPayload + ".invalidsig", now);

        // Then
        assertTrue(verifiedBefore.valid());
        assertNotNull(verifiedBefore.claims());
        assertEquals(SplitAuthHeaders.SPLIT_ISSUER, verifiedBefore.claims().issuer());
        assertEquals(SplitAuthHeaders.SPLIT_AUDIENCE, verifiedBefore.claims().audience());
        assertEquals(SplitAuthHeaders.TOKEN_TYPE_ACCESS, verifiedBefore.claims().tokenType());
        assertEquals(sessionId, verifiedBefore.claims().sessionId());
        assertTrue(SplitAuthHeaders.ALLOWED_ASYMMETRIC_ALGORITHMS.contains(verifiedBefore.claims().algorithm()));

        assertTrue(stillValidAfterRotation.valid(), "Previous public key must remain verifiable during rotation");
        assertFalse(rejectedAfterKeyRevoke.valid(), "Revoked key ID must be rejected immediately");
        assertEquals(401, rejectedAfterKeyRevoke.httpStatus());

        assertFalse(forgedHs256.valid(), "Monolith HS256 / unknown kid must never verify on split issuer");
        assertEquals(401, forgedHs256.httpStatus());
    }

    @Test
    void givenLegacySidlessToken_whenVerifyingInSplitMode_thenRejectedForReauthentication() {
        // Given
        SplitJwtVerifier verifier = loadJwtVerifier();
        Instant now = Instant.now();

        // When
        String sidlessToken = verifier.issueAccessToken(UUID.randomUUID(), "legacy@demo.local", 0, null, now);
        SplitJwtVerificationResult result = verifier.verifyAccessToken(sidlessToken, now);

        // Then
        assertFalse(result.valid(), "Legacy sid-less tokens must require reauthentication in split demo");
        assertEquals(401, result.httpStatus());
        assertEquals(SplitJwtVerificationResult.CODE_MISSING_SESSION_ID, result.problemCode());
    }

    @Test
    void givenLiveSessionAndRevocation_whenEvaluatingDecision_thenNo30sPositiveCacheAndImmediateRevocation() {
        // Given
        SplitJwtVerifier verifier = loadJwtVerifier();
        InternalAuthDecisionService decisionService = loadDecisionService();
        Instant now = Instant.now();
        UUID userId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        String jwt = verifier.issueAccessToken(userId, "member@demo.local", 1, sessionId, now);

        // When — first live check allowed, then session family revoked, immediate second check must deny
        AuthDecisionResponse beforeRevoke = decisionService.evaluate(new AuthDecisionRequest(
                "gateway", InternalCallerOperation.AUTH_VERIFY_SESSION, RouteTransport.REST,
                CredentialKind.ACCESS_JWT, jwt, null, "corr-1", UUID.randomUUID(),
                now, now.plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS), false));

        decisionService.revokeSessionFamily(userId, sessionId);

        AuthDecisionResponse immediatelyAfterRevoke = decisionService.evaluate(new AuthDecisionRequest(
                "gateway", InternalCallerOperation.AUTH_VERIFY_SESSION, RouteTransport.REST,
                CredentialKind.ACCESS_JWT, jwt, null, "corr-2", UUID.randomUUID(),
                now.plusMillis(5), now.plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS), false));

        // Then
        assertEquals(AuthDecisionStatus.ALLOW, beforeRevoke.status());
        assertFalse(beforeRevoke.cacheable(), "No 30-second positive cache allowed in split auth");
        assertEquals(AuthDecisionStatus.DENY_REVOKED, immediatelyAfterRevoke.status());
        assertEquals(401, immediatelyAfterRevoke.httpStatus());
    }

    @Test
    void givenRedisUnavailable_whenEvaluatingRequiredCheck_thenFailsClosedWith503() {
        // Given
        SplitJwtVerifier verifier = loadJwtVerifier();
        InternalAuthDecisionService decisionService = loadDecisionService();
        Instant now = Instant.now();
        String jwt = verifier.issueAccessToken(UUID.randomUUID(), "owner@demo.local", 1, UUID.randomUUID(), now);

        // When
        AuthDecisionResponse result = decisionService.evaluate(new AuthDecisionRequest(
                "gateway", InternalCallerOperation.AUTH_VERIFY_SESSION, RouteTransport.REST,
                CredentialKind.ACCESS_JWT, jwt, null, "corr-redis-down", UUID.randomUUID(),
                now, now.plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS), true));

        // Then
        assertEquals(AuthDecisionStatus.UNAVAILABLE_DEPENDENCY, result.status());
        assertEquals(503, result.httpStatus());
        assertEquals(AuthDecisionResponse.CODE_DEPENDENCY_UNAVAILABLE, result.problemCode());
    }

    @Test
    void givenWrongTransportCredentialsUnauthorizedCallerOrReplay_whenEvaluating_thenDenied() {
        // Given
        SplitJwtVerifier verifier = loadJwtVerifier();
        InternalAuthDecisionService decisionService = loadDecisionService();
        Instant now = Instant.now();
        String jwt = verifier.issueAccessToken(UUID.randomUUID(), "owner@demo.local", 1, UUID.randomUUID(), now);
        String pat = "dfp_0123456789abABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-a";
        UUID replayedAssertionId = UUID.randomUUID();

        // When
        AuthDecisionResponse patOnRest = decisionService.evaluate(new AuthDecisionRequest(
                "gateway", InternalCallerOperation.AUTH_VERIFY_SESSION, RouteTransport.REST,
                CredentialKind.PERSONAL_ACCESS_TOKEN, pat, null, "corr-pat-rest", UUID.randomUUID(),
                now, now.plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS), false));
        AuthDecisionResponse patOnStomp = decisionService.evaluate(new AuthDecisionRequest(
                "gateway", InternalCallerOperation.AUTH_VERIFY_SESSION, RouteTransport.STOMP,
                CredentialKind.PERSONAL_ACCESS_TOKEN, pat, null, "corr-pat-stomp", UUID.randomUUID(),
                now, now.plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS), false));
        AuthDecisionResponse jwtOnMcp = decisionService.evaluate(new AuthDecisionRequest(
                "gateway", InternalCallerOperation.AUTH_VERIFY_PAT_MCP, RouteTransport.MCP,
                CredentialKind.ACCESS_JWT, jwt, null, "corr-jwt-mcp", UUID.randomUUID(),
                now, now.plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS), false));
        AuthDecisionResponse unauthorizedCaller = decisionService.evaluate(new AuthDecisionRequest(
                "board", InternalCallerOperation.AUTH_VERIFY_PAT_MCP, RouteTransport.MCP,
                CredentialKind.PERSONAL_ACCESS_TOKEN, pat, null, "corr-bad-caller", UUID.randomUUID(),
                now, now.plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS), false));

        // Assertion replay check
        decisionService.evaluate(new AuthDecisionRequest(
                "gateway", InternalCallerOperation.AUTH_VERIFY_SESSION, RouteTransport.REST,
                CredentialKind.ACCESS_JWT, jwt, null, "corr-replay-1", replayedAssertionId,
                now, now.plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS), false));
        AuthDecisionResponse replayed = decisionService.evaluate(new AuthDecisionRequest(
                "gateway", InternalCallerOperation.AUTH_VERIFY_SESSION, RouteTransport.REST,
                CredentialKind.ACCESS_JWT, jwt, null, "corr-replay-2", replayedAssertionId,
                now, now.plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS), false));

        // Then
        assertEquals(AuthDecisionStatus.DENY_WRONG_TRANSPORT, patOnRest.status());
        assertEquals(AuthDecisionStatus.DENY_WRONG_TRANSPORT, patOnStomp.status());
        assertEquals(AuthDecisionStatus.DENY_WRONG_TRANSPORT, jwtOnMcp.status());
        assertEquals(AuthDecisionStatus.DENY_UNAUTHORIZED_CALLER, unauthorizedCaller.status());
        assertEquals(403, unauthorizedCaller.httpStatus());
        assertEquals(AuthDecisionStatus.DENY_REPLAYED_ASSERTION, replayed.status());
    }

    @Test
    void givenUnboundGitHubIdWithMatchingEmail_whenCheckingPrebindingGuard_thenRefusesAutoLinkAndProvisioning() {
        // Given
        InternalAuthDecisionService decisionService = loadDecisionService();

        // When
        boolean allowed = decisionService.isPreboundOAuthIdentityAllowed(999_999_999L, "owner@demo.local");

        // Then
        assertFalse(allowed, "Restricted split mode must never auto-link by email or provision unbound GitHub IDs");
    }
}
