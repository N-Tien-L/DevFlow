package io.devflow.notification.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Plain text content. Clients must render title/content as text, never as HTML.
 *
 * @param details what a client needs to write the text in the reader's language; null for most alerts and old ones
 */
public record NotificationResponse(
        UUID id, UUID eventId, UUID workspaceId, String type, String title, String content,
        UUID referenceId, boolean isRead, Instant createdAt, Instant readAt,
        NotificationDetails details) {

    public NotificationResponse(UUID id, UUID eventId, UUID workspaceId, String type, String title, String content,
            UUID referenceId, boolean isRead, Instant createdAt, Instant readAt) {
        this(id, eventId, workspaceId, type, title, content, referenceId, isRead, createdAt, readAt, null);
    }
}
