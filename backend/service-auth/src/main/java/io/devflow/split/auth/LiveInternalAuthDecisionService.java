package io.devflow.split.auth;

import static io.devflow.split.contract.auth.AuthDecisionResponse.*;
import static io.devflow.split.contract.auth.AuthDecisionStatus.*;
import static io.devflow.split.contract.auth.SplitAuthHeaders.INTERNAL_BUDGET_MS;
import static io.devflow.split.contract.auth.SplitAuthHeaders.PAT_PREFIX;

import io.devflow.split.contract.auth.AuthDecisionRequest;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.AuthDecisionStatus;
import io.devflow.split.contract.auth.CredentialKind;
import io.devflow.split.contract.auth.InternalAuthDecisionService;
import io.devflow.split.contract.auth.InternalCallerOperation;
import io.devflow.split.contract.auth.SplitJwtClaims;
import io.devflow.split.contract.auth.SplitJwtVerificationResult;
import io.devflow.split.contract.auth.SplitJwtVerifier;
import io.devflow.split.contract.route.ServiceOwner;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.springframework.dao.DataAccessException;

public final class LiveInternalAuthDecisionService implements InternalAuthDecisionService {
    private static final ReplayWindow LOCAL_REPLAY_WINDOW = new ReplayWindow();

    private final SplitJwtVerifier jwt;
    private final SplitAuthState state;
    private final BooleanSupplier redisAvailable;
    private final Clock clock;
    private final ReplayWindow replayWindow;

    public LiveInternalAuthDecisionService() {
        this(new AsymmetricSplitJwtVerifier(), LocalSplitAuthState.SHARED, () -> true, Clock.systemUTC(),
                LOCAL_REPLAY_WINDOW);
    }

    /** The required Redis probe is supplied by the private runtime wiring. */
    public LiveInternalAuthDecisionService(SplitJwtVerifier jwt, SplitAuthJdbcSessionVerifier state,
                                           BooleanSupplier redisAvailable, Clock clock) {
        this(jwt, state, redisAvailable, clock, new ReplayWindow());
    }

    private LiveInternalAuthDecisionService(SplitJwtVerifier jwt, SplitAuthState state,
                                            BooleanSupplier redisAvailable, Clock clock, ReplayWindow replayWindow) {
        this.jwt = Objects.requireNonNull(jwt);
        this.state = Objects.requireNonNull(state);
        this.redisAvailable = Objects.requireNonNull(redisAvailable);
        this.clock = Objects.requireNonNull(clock);
        this.replayWindow = replayWindow;
    }

    @Override
    public AuthDecisionResponse evaluate(AuthDecisionRequest request) {
        Instant now = clock.instant();
        if (request.isDeadlineExpired(request.requestTime()) || request.isDeadlineExpired(now)
                || request.requestTime().isAfter(now.plusMillis(INTERNAL_BUDGET_MS))) {
            return stale(now);
        }
        Instant deadline = earlier(request.deadline(), request.requestTime().plusMillis(INTERNAL_BUDGET_MS));
        if (!now.isBefore(deadline)) {
            return stale(now);
        }
        if (request.operation().owner() != ServiceOwner.AUTH
                || !request.operation().isPermittedCaller(request.callerService())) {
            return deny(DENY_UNAUTHORIZED_CALLER, 403, CODE_FORBIDDEN, now);
        }
        if (!matchesTransport(request)) {
            return deny(DENY_WRONG_TRANSPORT, 401, CODE_WRONG_TRANSPORT, now);
        }
        if (request.simulateRedisUnavailable() || !requiredRedisAvailable()) {
            return unavailable(CODE_DEPENDENCY_UNAVAILABLE, clock.instant());
        }

        try {
            Instant checkedAt = clock.instant();
            if (!checkedAt.isBefore(deadline)) {
                return stale(checkedAt);
            }
            return request.credentialKind() == CredentialKind.PERSONAL_ACCESS_TOKEN
                    ? evaluatePat(request, checkedAt, deadline)
                    : evaluateSession(request, checkedAt, deadline);
        } catch (DataAccessException unavailable) {
            return unavailable(CODE_DEPENDENCY_UNAVAILABLE, clock.instant());
        }
    }

    private AuthDecisionResponse evaluateSession(AuthDecisionRequest request, Instant now, Instant deadline) {
        SplitJwtVerificationResult verified = jwt.verifyAccessToken(request.presentedCredential(), now);
        if (!verified.valid()) {
            AuthDecisionStatus status = SplitJwtVerificationResult.CODE_MISSING_SESSION_ID.equals(verified.problemCode())
                    ? DENY_LEGACY_SID_REQUIRED : DENY_INVALID_IDENTITY;
            return deny(status, 401, verified.problemCode(), now);
        }
        SplitJwtClaims claims = verified.claims();
        ReplayWindow.Result replay = replayWindow.reserve(request.assertionId(), now, deadline);
        if (replay == ReplayWindow.Result.REPLAYED) {
            return deny(DENY_REPLAYED_ASSERTION, 401, CODE_REPLAYED_ASSERTION, now);
        }
        if (replay == ReplayWindow.Result.FULL) {
            return unavailable(CODE_DEPENDENCY_UNAVAILABLE, now);
        }
        if (!state.isSessionLive(claims, now)) {
            return deny(DENY_REVOKED, 401, CODE_SESSION_REVOKED, clock.instant());
        }
        return authorizeWorkspace(request, claims.userId(), claims.sessionId(), claims.tokenVersion(),
                claims.expiresAt(), deadline);
    }

    private AuthDecisionResponse evaluatePat(AuthDecisionRequest request, Instant now, Instant deadline) {
        Optional<SplitAuthState.PatOwner> owner = state.verifyMcpPat(request.presentedCredential(), now);
        if (owner.isEmpty()) {
            return deny(DENY_INVALID_IDENTITY, 401, CODE_UNAUTHORIZED, clock.instant());
        }
        ReplayWindow.Result replay = replayWindow.reserve(request.assertionId(), now, deadline);
        if (replay == ReplayWindow.Result.REPLAYED) {
            return deny(DENY_REPLAYED_ASSERTION, 401, CODE_REPLAYED_ASSERTION, now);
        }
        if (replay == ReplayWindow.Result.FULL) {
            return unavailable(CODE_DEPENDENCY_UNAVAILABLE, now);
        }
        SplitAuthState.PatOwner actor = owner.get();
        return authorizeWorkspace(request, actor.userId(), null, actor.tokenVersion(), actor.expiresAt(), deadline);
    }

    private AuthDecisionResponse authorizeWorkspace(AuthDecisionRequest request, UUID userId, UUID sessionId,
                                                     int version, Instant credentialExpiry, Instant deadline) {
        UUID workspace = request.targetWorkspaceId();
        if (workspace == null && requiresWorkspace(request.operation())) {
            return deny(DENY_FORBIDDEN, 403, CODE_FORBIDDEN, clock.instant());
        }
        if (workspace != null && !state.isWorkspaceMember(userId, workspace)) {
            return deny(DENY_FORBIDDEN, 403, CODE_FORBIDDEN, clock.instant());
        }
        Instant decidedAt = clock.instant();
        Instant expiresAt = earlier(deadline, decidedAt.plusMillis(INTERNAL_BUDGET_MS));
        if (credentialExpiry != null) {
            expiresAt = earlier(credentialExpiry, expiresAt);
        }
        return decidedAt.isBefore(expiresAt)
                ? allow(userId, sessionId, version, workspace, request.callerService(), request.assertionId(),
                        decidedAt, expiresAt)
                : stale(decidedAt);
    }

    private static boolean matchesTransport(AuthDecisionRequest request) {
        String token = request.presentedCredential();
        boolean pat = token != null && token.startsWith(PAT_PREFIX);
        return switch (request.transport()) {
            case MCP -> request.credentialKind() == CredentialKind.PERSONAL_ACCESS_TOKEN && pat
                    && request.operation() == InternalCallerOperation.AUTH_VERIFY_PAT_MCP;
            case REST, STOMP -> request.credentialKind() == CredentialKind.ACCESS_JWT && !pat
                    && request.operation() != InternalCallerOperation.AUTH_VERIFY_PAT_MCP;
            case WEBHOOK, INTERNAL -> false;
        };
    }

    private boolean requiredRedisAvailable() {
        try {
            return redisAvailable.getAsBoolean();
        } catch (RuntimeException failedProbe) {
            return false;
        }
    }

    private static boolean requiresWorkspace(InternalCallerOperation operation) {
        return operation == InternalCallerOperation.AUTH_CHECK_WORKSPACE_MEMBERSHIP
                || operation == InternalCallerOperation.AUTH_CHECK_WRITE_ACCESS;
    }

    private static AuthDecisionResponse stale(Instant now) {
        return deny(DENY_STALE_DECISION, 401, CODE_UNAUTHORIZED, now);
    }

    private static Instant earlier(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    @Override
    public boolean isPreboundOAuthIdentityAllowed(long githubUserId, String githubEmail) {
        if (githubUserId <= 0) {
            return false;
        }
        try {
            return state.isPreboundGitHubId(githubUserId);
        } catch (DataAccessException unavailable) {
            return false;
        }
    }

    @Override
    public void revokeSessionFamily(UUID userId, UUID sessionId) {
        state.revokeSessionFamily(Objects.requireNonNull(userId), Objects.requireNonNull(sessionId), clock.instant());
    }

    @Override
    public void revokeAllUserSessions(UUID userId) {
        state.revokeAllUserSessions(Objects.requireNonNull(userId), clock.instant());
    }

    private static final class ReplayWindow {
        private static final int MAX_ASSERTIONS = 8192;

        private final Set<UUID> seen = new HashSet<>();
        private final PriorityQueue<Assertion> expirations =
                new PriorityQueue<>(Comparator.comparing(Assertion::expiresAt));

        synchronized Result reserve(UUID id, Instant now, Instant deadline) {
            while (!expirations.isEmpty() && !now.isBefore(expirations.element().expiresAt())) {
                seen.remove(expirations.remove().id());
            }
            if (seen.contains(id)) {
                return Result.REPLAYED;
            }
            if (seen.size() >= MAX_ASSERTIONS) {
                return Result.FULL;
            }
            Instant minimumExpiry = now.plusMillis(INTERNAL_BUDGET_MS);
            seen.add(id);
            expirations.add(new Assertion(id, minimumExpiry.isAfter(deadline) ? minimumExpiry : deadline));
            return Result.RESERVED;
        }

        private enum Result { RESERVED, REPLAYED, FULL }

        private record Assertion(UUID id, Instant expiresAt) {}
    }
}
