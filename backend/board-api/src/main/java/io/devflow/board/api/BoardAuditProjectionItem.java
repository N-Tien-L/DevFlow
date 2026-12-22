package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Privacy-safe Board audit item projected by {@link BoardApi#findWorkspaceAuditSlice} (T-064).
 * Strips {@code client_ip}, {@code correlation_id}, {@code source_event_id}, and raw mutation payloads.
 */
public record BoardAuditProjectionItem(
        UUID localId,
        String action,
        String resourceType,
        UUID resourceId,
        BoardAuditActorKind actorKind,
        UUID actorId,
        List<String> changedFields,
        Instant occurredAt
) {
    public BoardAuditProjectionItem {
        Objects.requireNonNull(localId, "localId must not be null");
        Objects.requireNonNull(action, "action must not be null");
        Objects.requireNonNull(resourceType, "resourceType must not be null");
        Objects.requireNonNull(actorKind, "actorKind must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        changedFields = changedFields == null ? List.of() : List.copyOf(changedFields);
    }
}
