package io.devflow.split.contract.auth;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Live Auth decision contract shared by gateway, service-auth, and service-board.
 *
 * <p>Enforces two invariants at construction time:
 * <ul>
 *   <li>Positive decisions are NEVER cacheable ({@code cacheable == false}, no 30-second positive cache).</li>
 *   <li>Dependency failures (Auth or required Redis outage) fail closed with HTTP 503.</li>
 * </ul>
 */
public record AuthDecisionResponse(
        AuthDecisionStatus status,
        int httpStatus,
        String problemCode,
        UUID actorUserId,
        UUID sessionId,
        int tokenVersion,
        UUID workspaceId,
        String boundCallerService,
        UUID boundAssertionId,
        Instant decidedAt,
        Instant expiresAt,
        boolean cacheable
) {
    public static final String CODE_DEPENDENCY_UNAVAILABLE = "AUTH_DEPENDENCY_UNAVAILABLE";
    public static final String CODE_SESSION_REVOKED = "AUTH_SESSION_REVOKED";
    public static final String CODE_FORBIDDEN = "AUTH_FORBIDDEN";
    public static final String CODE_UNAUTHORIZED = "AUTH_UNAUTHORIZED";
    public static final String CODE_WRONG_TRANSPORT = "AUTH_CREDENTIAL_WRONG_TRANSPORT";
    public static final String CODE_REPLAYED_ASSERTION = "AUTH_REPLAYED_ASSERTION";

    public AuthDecisionResponse {
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(decidedAt, "decidedAt must not be null");
        if (status == AuthDecisionStatus.ALLOW) {
            if (cacheable) {
                throw new IllegalArgumentException("Positive split auth decisions must never be cached (no 30s cache)");
            }
            Objects.requireNonNull(actorUserId, "ALLOW decision requires actorUserId");
            Objects.requireNonNull(expiresAt, "ALLOW decision requires short-lived expiresAt");
            if (httpStatus != 200) {
                throw new IllegalArgumentException("ALLOW decision must use HTTP 200");
            }
        }
        if (status == AuthDecisionStatus.UNAVAILABLE_DEPENDENCY && httpStatus != 503) {
            throw new IllegalArgumentException("Dependency failure must fail closed with HTTP 503");
        }
        if (status != AuthDecisionStatus.ALLOW && (problemCode == null || problemCode.isBlank())) {
            throw new IllegalArgumentException("Denied/unavailable decision requires an RFC 7807 problemCode");
        }
    }

    public boolean isAllowedAndFresh(Instant now) {
        return status == AuthDecisionStatus.ALLOW && expiresAt != null && now.isBefore(expiresAt);
    }

    public static AuthDecisionResponse allow(UUID actorUserId, UUID sessionId, int tokenVersion,
                                             UUID workspaceId, String callerService, UUID assertionId,
                                             Instant decidedAt, Instant expiresAt) {
        return new AuthDecisionResponse(AuthDecisionStatus.ALLOW, 200, null, actorUserId, sessionId,
                tokenVersion, workspaceId, callerService, assertionId, decidedAt, expiresAt, false);
    }

    public static AuthDecisionResponse deny(AuthDecisionStatus status, int httpStatus, String problemCode,
                                            Instant decidedAt) {
        return new AuthDecisionResponse(status, httpStatus, problemCode, null, null, 0,
                null, null, null, decidedAt, null, false);
    }

    public static AuthDecisionResponse unavailable(String problemCode, Instant decidedAt) {
        return new AuthDecisionResponse(AuthDecisionStatus.UNAVAILABLE_DEPENDENCY, 503, problemCode,
                null, null, 0, null, null, null, decidedAt, null, false);
    }
}
