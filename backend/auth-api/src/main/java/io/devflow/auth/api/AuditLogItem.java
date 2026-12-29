package io.devflow.auth.api;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Privacy-safe unified workspace audit event item returned by {@code GET /api/v1/audit-logs} and
 * {@code GET /api/v1/audit-logs/export} (T-064). Never contains email, client IP, correlation ID,
 * invitation tokens, comment bodies, or raw before/after values.
 */
public record AuditLogItem(
        String id,
        AuditEventSource source,
        String action,
        String resourceType,
        UUID resourceId,
        AuditActorKind actorKind,
        UUID actorId,
        List<String> changedFields,
        Instant occurredAt
) {
    public AuditLogItem {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(source, "source must not be null");
        Objects.requireNonNull(action, "action must not be null");
        Objects.requireNonNull(resourceType, "resourceType must not be null");
        Objects.requireNonNull(actorKind, "actorKind must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        changedFields = changedFields == null ? List.of() : List.copyOf(changedFields);
    }
}
