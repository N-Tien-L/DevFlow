package io.devflow.notification.api;

import io.devflow.notification.api.NotificationPreferences.Category;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record NotificationDigestPreview(String zoneId, LocalDate localDate, Instant scheduledAt,
        long total, List<Item> items, boolean truncated) {
    public record Item(Category category, Instant occurredAt, UUID workspaceId, UUID taskId) {}
}
