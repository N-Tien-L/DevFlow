package io.devflow.board.api;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Bounded keyset query for {@link BoardApi#findWorkspaceAuditSlice} (T-064).
 *
 * @param workspaceId      required workspace scope
 * @param actorId          optional strict UUID actor filter (excludes {@code SYSTEM_GIT} rows)
 * @param action           optional allowlisted Board audit action (one of the 20 frozen Board actions)
 * @param from             optional inclusive lower bound (UTC instant)
 * @param to               optional inclusive upper bound (UTC instant)
 * @param cutoff           required inclusive upper bound (microsecond-truncated UTC instant)
 * @param beforeOccurredAt optional keyset continuation timestamp (paired with {@code beforeLocalId})
 * @param beforeLocalId    optional keyset continuation UUID (unsigned 128-bit ordering matching PG17/H2)
 * @param limit            batch limit ({@code 1..500})
 */
public record WorkspaceAuditSliceQuery(
        UUID workspaceId,
        UUID actorId,
        String action,
        Instant from,
        Instant to,
        Instant cutoff,
        Instant beforeOccurredAt,
        UUID beforeLocalId,
        int limit
) {
    public static final int MAX_LIMIT = 500;

    public WorkspaceAuditSliceQuery {
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        Objects.requireNonNull(cutoff, "cutoff must not be null");
        if ((beforeOccurredAt == null) != (beforeLocalId == null)) {
            throw new IllegalArgumentException("beforeOccurredAt and beforeLocalId must be supplied together");
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT);
        }
    }
}
