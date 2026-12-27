package io.devflow.split.auth;

import static io.devflow.split.contract.auth.AuthDecisionStatus.*;
import static io.devflow.split.contract.auth.CredentialKind.*;
import static io.devflow.split.contract.auth.InternalCallerOperation.*;
import static io.devflow.split.contract.route.RouteTransport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import io.devflow.split.contract.auth.AuthDecisionRequest;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.CredentialKind;
import io.devflow.split.contract.auth.InternalCallerOperation;
import io.devflow.split.contract.auth.SplitJwtClaims;
import io.devflow.split.contract.auth.SplitJwtVerificationResult;
import io.devflow.split.contract.auth.SplitJwtVerifier;
import io.devflow.split.contract.route.RouteTransport;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

class LiveInternalAuthDecisionServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-25T04:05:06Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String PAT = "dfp_0123456789ab" + "x".repeat(43);

    private final SplitJwtVerifier jwt = mock(SplitJwtVerifier.class);
    private final SplitAuthJdbcSessionVerifier state = mock(SplitAuthJdbcSessionVerifier.class);
    private final BooleanSupplier redis = mock(BooleanSupplier.class);
    private final LiveInternalAuthDecisionService decisions = new LiveInternalAuthDecisionService(jwt, state, redis, CLOCK);

    @Test
    void liveRedisProbeRequiresAResponseAndRedisLossFailsClosed() throws Exception {
        var loopback = InetAddress.getLoopbackAddress();
        BooleanSupplier probe;
        try (var redis = new ServerSocket(0, 1, loopback);
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            redis.setSoTimeout(1_000);
            probe = LiveInternalAuthDecisionService.redisProbe(loopback.getHostAddress(), redis.getLocalPort());
            var response = executor.submit(() -> {
                try (var client = redis.accept()) {
                    client.setSoTimeout(1_000);
                    byte[] command = client.getInputStream().readNBytes(14);
                    client.getOutputStream().write("+PONG\r\n".getBytes(StandardCharsets.US_ASCII));
                    return new String(command, StandardCharsets.US_ASCII);
                }
            });
            assertThat(probe.getAsBoolean()).isTrue();
            assertThat(response.get(1, TimeUnit.SECONDS)).isEqualTo("*1\r\n$4\r\nPING\r\n");
        }
        var runtime = new LiveInternalAuthDecisionService(jwt, state, probe, CLOCK);
        acceptJwt();
        assertThat(runtime.evaluate(request("gateway", AUTH_VERIFY_SESSION, REST, ACCESS_JWT, "jwt")).httpStatus())
                .isEqualTo(503);
        verifyNoInteractions(state);
    }

    @Test
    void expiredDeadlinePrecedesAllowlistReplayAndDependencies() {
        UUID assertion = UUID.randomUUID();
        AuthDecisionRequest expired = new AuthDecisionRequest("auth", BOARD_FIND_BOARD, REST, ACCESS_JWT,
                "invalid", null, "test", assertion, NOW, NOW, true);
        assertThat(decisions.evaluate(expired).status()).isEqualTo(DENY_STALE_DECISION);

        AuthDecisionRequest sameAssertion = new AuthDecisionRequest("gateway", AUTH_VERIFY_SESSION, REST, ACCESS_JWT,
                "jwt", null, "test", assertion, NOW, NOW.plusSeconds(2), true);
        verifyNoInteractions(jwt);
        acceptJwt();
        assertThat(decisions.evaluate(sameAssertion).status()).isEqualTo(UNAVAILABLE_DEPENDENCY);
        verifyNoInteractions(state, redis);
    }

    @Test
    void deniesAuthToBoardAndRefusesToAnswerForOtherOwners() {
        for (String caller : new String[] {"auth", "gitci"}) {
            AuthDecisionResponse result = decisions.evaluate(request(caller, BOARD_FIND_BOARD, REST, ACCESS_JWT, "jwt"));
            assertThat(result.status()).isEqualTo(DENY_UNAUTHORIZED_CALLER);
            assertThat(result.httpStatus()).isEqualTo(403);
        }
        verifyNoInteractions(jwt, state, redis);
    }

    @Test
    void invalidTransportDoesNotConsumeReplayWindowAndMcpPatIsRestrictedToMcpVerify() {
        AuthDecisionRequest wrongTransport = request("gateway", AUTH_VERIFY_SESSION, REST, ACCESS_JWT, PAT);
        assertThat(decisions.evaluate(wrongTransport).status()).isEqualTo(DENY_WRONG_TRANSPORT);
        assertThat(decisions.evaluate(wrongTransport).status()).isEqualTo(DENY_WRONG_TRANSPORT);

        AuthDecisionRequest patOnWorkspaceCheck = request(
                "board", AUTH_CHECK_WORKSPACE_MEMBERSHIP, MCP, PERSONAL_ACCESS_TOKEN, PAT);
        assertThat(decisions.evaluate(patOnWorkspaceCheck).status()).isEqualTo(DENY_WRONG_TRANSPORT);
        verifyNoInteractions(jwt, state, redis);
    }

    @Test
    void deniedTransportsAndCredentialMismatchesNeverReachVerification() {
        assertThat(decisions.evaluate(request("gateway", AUTH_VERIFY_SESSION, REST, PERSONAL_ACCESS_TOKEN, PAT)).status())
                .isEqualTo(DENY_WRONG_TRANSPORT);
        assertThat(decisions.evaluate(request("gateway", AUTH_VERIFY_SESSION, STOMP, ACCESS_JWT, PAT)).status())
                .isEqualTo(DENY_WRONG_TRANSPORT);
        assertThat(decisions.evaluate(request("gateway", AUTH_VERIFY_PAT_MCP, MCP, ACCESS_JWT, "jwt")).status())
                .isEqualTo(DENY_WRONG_TRANSPORT);
        assertThat(decisions.evaluate(request("gateway", AUTH_VERIFY_PAT_MCP, MCP, PERSONAL_ACCESS_TOKEN, "jwt")).status())
                .isEqualTo(DENY_WRONG_TRANSPORT);
        assertThat(decisions.evaluate(request("gateway", AUTH_VERIFY_SESSION, REST, REFRESH_JWT, "jwt")).status())
                .isEqualTo(DENY_WRONG_TRANSPORT);
        verifyNoInteractions(jwt, state, redis);
    }

    @Test
    void rejectedPatNeverFallsBackToJwt() {
        when(redis.getAsBoolean()).thenReturn(true);
        when(state.verifyMcpPat(PAT, NOW)).thenReturn(Optional.empty());
        AuthDecisionResponse result = decisions.evaluate(request("gateway", AUTH_VERIFY_PAT_MCP, MCP,
                PERSONAL_ACCESS_TOKEN, PAT));
        assertThat(result.status()).isEqualTo(DENY_INVALID_IDENTITY);
        verifyNoInteractions(jwt);
    }

    @Test
    void rejectedJwtNeverFallsBackToPatOrReachesAStore() {
        when(jwt.verifyAccessToken("jwt", NOW))
                .thenReturn(SplitJwtVerificationResult.rejected(401, SplitJwtVerificationResult.CODE_INVALID_TOKEN));
        AuthDecisionResponse result = decisions.evaluate(request("gateway", AUTH_VERIFY_SESSION, REST, ACCESS_JWT, "jwt"));
        assertThat(result.status()).isEqualTo(DENY_INVALID_IDENTITY);
        var local = decisions.authenticateLocal("jwt", NOW.plusSeconds(2));
        assertThat(local.status()).isEqualTo(401);
        assertThat(local.code()).isEqualTo(SplitJwtVerificationResult.CODE_INVALID_TOKEN);
        verifyNoInteractions(redis, state);
    }

    @Test
    void aTokenThatExpiresDuringTheChecksIsExpiredNotRevoked() {
        Clock ticking = mock(Clock.class);
        when(ticking.instant()).thenReturn(NOW, NOW, NOW, NOW.plusSeconds(1));
        when(redis.getAsBoolean()).thenReturn(true);
        when(state.isSessionLive(any(), any())).thenReturn(true);
        when(jwt.verifyAccessToken("jwt", NOW)).thenReturn(SplitJwtVerificationResult.accepted(claims(NOW.plusSeconds(1))));
        var local = new LiveInternalAuthDecisionService(jwt, state, redis, ticking)
                .authenticateLocal("jwt", NOW.plusSeconds(2));
        assertThat(local.status()).isEqualTo(401);
        assertThat(local.code()).isEqualTo(SplitJwtVerificationResult.CODE_TOKEN_EXPIRED);
    }

    @Test
    void requiredRedisProbeFailureProduces503BeforeTheLiveLookup() {
        acceptJwt();
        when(redis.getAsBoolean()).thenThrow(new IllegalStateException("Redis unreachable"));
        AuthDecisionResponse result = decisions.evaluate(request("gateway", AUTH_VERIFY_SESSION, REST, ACCESS_JWT, "jwt"));
        assertUnavailable(result);
        verifyNoInteractions(state);
    }

    @Test
    void liveStateDependencyFailureProduces503() {
        when(redis.getAsBoolean()).thenReturn(true);
        when(state.verifyMcpPat(any(), any())).thenThrow(new DataAccessResourceFailureException("database unavailable"));
        assertUnavailable(decisions.evaluate(request("gateway", AUTH_VERIFY_PAT_MCP, MCP, PERSONAL_ACCESS_TOKEN, PAT)));
    }

    @Test
    void sidlessJwtRequiresReauthenticationWithoutLiveLookup() {
        when(redis.getAsBoolean()).thenReturn(true);
        when(jwt.verifyAccessToken("legacy", NOW)).thenReturn(
                SplitJwtVerificationResult.rejected(401, SplitJwtVerificationResult.CODE_MISSING_SESSION_ID));
        AuthDecisionResponse result = decisions.evaluate(request("gateway", AUTH_VERIFY_SESSION, REST, ACCESS_JWT, "legacy"));
        assertThat(result.status()).isEqualTo(DENY_LEGACY_SID_REQUIRED);
        assertThat(result.httpStatus()).isEqualTo(401);
        verifyNoInteractions(state);
    }

    @Test
    void redisProbeRejectsNoauthAndRequiresAuthenticatedPong(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        // 1. Server replies -NOAUTH -> probe MUST fail closed (false)
        try (var server = new java.net.ServerSocket(0)) {
            Thread responder = Thread.ofVirtual().start(() -> {
                try (var client = server.accept()) {
                    client.getInputStream().read(new byte[64]);
                    client.getOutputStream().write("-NOAUTH Authentication required.\r\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                } catch (Exception ignored) {
                }
            });
            assertThat(LiveInternalAuthDecisionService.redisProbe("127.0.0.1", server.getLocalPort()).getAsBoolean()).isFalse();
            responder.join(1000);
        }

        // 2. Server expects AUTH + PING and replies +OK\r\n+PONG\r\n -> probe succeeds (true)
        java.nio.file.Path secretFile = dir.resolve("cache");
        java.nio.file.Files.writeString(secretFile, "requirepass supersecret\n");
        try (var server = new java.net.ServerSocket(0)) {
            Thread responder = Thread.ofVirtual().start(() -> {
                try (var client = server.accept()) {
                    byte[] buf = new byte[256];
                    int read = client.getInputStream().read(buf);
                    String req = new String(buf, 0, Math.max(0, read), java.nio.charset.StandardCharsets.UTF_8);
                    if (req.contains("AUTH") && req.contains("supersecret") && req.contains("PING")) {
                        client.getOutputStream().write("+OK\r\n+PONG\r\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    } else {
                        client.getOutputStream().write("-WRONGPASS\r\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    }
                } catch (Exception ignored) {
                }
            });
            assertThat(LiveInternalAuthDecisionService.redisProbe("127.0.0.1", server.getLocalPort(), secretFile.toString()).getAsBoolean()).isTrue();
            responder.join(1000);
        }
    }

    private void acceptJwt() {
        when(jwt.verifyAccessToken("jwt", NOW)).thenReturn(
                SplitJwtVerificationResult.accepted(claims(NOW.plusSeconds(60))));
    }

    private static SplitJwtClaims claims(Instant expiresAt) {
        return new SplitJwtClaims(UUID.randomUUID(), "user@example.test", "issuer", "audience", "access", 0,
                UUID.randomUUID(), UUID.randomUUID(), "key", "EdDSA", NOW.minusSeconds(1), expiresAt);
    }

    private static void assertUnavailable(AuthDecisionResponse result) {
        assertThat(result.status()).isEqualTo(UNAVAILABLE_DEPENDENCY);
        assertThat(result.httpStatus()).isEqualTo(503);
        assertThat(result.problemCode()).isEqualTo(AuthDecisionResponse.CODE_DEPENDENCY_UNAVAILABLE);
    }

    private static AuthDecisionRequest request(String caller, InternalCallerOperation operation, RouteTransport transport,
                                               CredentialKind kind, String credential) {
        return new AuthDecisionRequest(caller, operation, transport, kind, credential, null, "test",
                UUID.randomUUID(), NOW, NOW.plusSeconds(2), false);
    }
}
