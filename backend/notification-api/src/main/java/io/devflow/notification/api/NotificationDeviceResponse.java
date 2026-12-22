package io.devflow.notification.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Read-only view of an active registered mobile push device.
 * Never exposes the full raw Expo push token; {@code tokenPreview} contains only a masked suffix.
 */
public record NotificationDeviceResponse(
        UUID id,
        String platform,
        String deviceName,
        String tokenPreview,
        Instant createdAt,
        Instant lastSeenAt
) {
}
