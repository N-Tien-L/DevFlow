package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Privacy-safe public view of a Board or Task activity audit event.
 * Never exposes internal correlation IDs or client IP addresses.
 */
public record BoardActivityItem(
        UUID id,
        String action,
        String resourceType,
        UUID resourceId,
        String resourceLabel,
        UUID actorId,
        String cause,
        List<String> changedFields,
        UUID sourceColumnId,
        String sourceColumnName,
        UUID destinationColumnId,
        String destinationColumnName,
        Instant createdAt,
        UUID commentId,
        String commentOperation) {
}
