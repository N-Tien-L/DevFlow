package io.devflow.split.contract.transport;

import java.time.Instant;
import java.util.UUID;

/**
 * Authenticated operator authorization required for any quarantine or outbox replay (design.md §4.5).
 */
public record ReplayAuthorization(
        String operatorId,
        String operatorToken,
        String reason,
        UUID correlationId,
        Instant requestedAt) {

    public boolean isComplete() {
        return operatorId != null && !operatorId.isBlank()
                && operatorToken != null && !operatorToken.isBlank()
                && reason != null && !reason.isBlank()
                && correlationId != null
                && requestedAt != null;
    }
}
