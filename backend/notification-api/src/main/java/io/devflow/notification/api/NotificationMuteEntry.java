package io.devflow.notification.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Read-only entry returned by {@code GET /api/v1/notifications/mutes}.
 * {@code scope} is one of {@code WORKSPACE}, {@code BOARD}, or {@code TASK}.
 */
public record NotificationMuteEntry(
        UUID workspaceId,
        String scope,
        UUID targetId,
        Instant createdAt
) {
}
