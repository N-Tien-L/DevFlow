package io.devflow.gitci.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Operational summary of a FAILED Git domain event outbox entry.
 * Never exposes actor GitHub IDs, secrets, or raw webhook payloads.
 */
public record GitOutboxFailedItem(
        UUID id,
        UUID repositoryId,
        UUID taskId,
        String eventType,
        String repo,
        int attempts,
        Instant occurredAt,
        Instant createdAt) {
}
