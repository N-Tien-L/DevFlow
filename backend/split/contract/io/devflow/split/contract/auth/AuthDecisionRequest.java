package io.devflow.split.contract.auth;

import io.devflow.split.contract.route.RouteTransport;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Private synchronous verification/decision request sent to Auth by gateway or services (design.md §2, §5).
 *
 * <p>Callers never delegate arbitrary user IDs: actor identity is always derived from the presented
 * credential verified live against Auth state and required Redis checks.
 */
public record AuthDecisionRequest(
        String callerService,
        InternalCallerOperation operation,
        RouteTransport transport,
        CredentialKind credentialKind,
        String presentedCredential,
        UUID targetWorkspaceId,
        String correlationId,
        UUID assertionId,
        Instant requestTime,
        Instant deadline,
        boolean simulateRedisUnavailable
) {
    public AuthDecisionRequest {
        if (callerService == null || callerService.isBlank()) {
            throw new IllegalArgumentException("callerService must not be blank");
        }
        Objects.requireNonNull(operation, "operation must not be null");
        Objects.requireNonNull(transport, "transport must not be null");
        Objects.requireNonNull(credentialKind, "credentialKind must not be null");
        if (correlationId == null || correlationId.isBlank()) {
            throw new IllegalArgumentException("correlationId must not be blank");
        }
        Objects.requireNonNull(assertionId, "assertionId must not be null");
        Objects.requireNonNull(requestTime, "requestTime must not be null");
        Objects.requireNonNull(deadline, "deadline must not be null");
    }

    public boolean isDeadlineExpired(Instant now) {
        return !now.isBefore(deadline);
    }
}
