package io.devflow.notification.api;

import java.time.Instant;
import java.util.Map;

/**
 * User notification delivery preferences.
 *
 * <p>The six push and Quiet Hours / DND fields are nullable on input so legacy 4-field
 * {@code PUT /api/v1/notifications/preferences} payloads preserve existing push/DND values.
 * Responses from {@code GET} and {@code PUT} always populate non-null defaults for the boolean
 * and {@code HH:mm} fields ({@code snoozeUntil} is {@code null} when not snoozed).
 *
 * <p>{@code emailLanguage} ({@code vi} or {@code en}) follows the same rule: null on input keeps the stored value.
 */
public record NotificationPreferences(
        long version,
        String zoneId,
        String digestTime,
        Map<Category, Channel> channels,
        Boolean pushEnabled,
        Boolean quietHoursEnabled,
        String quietHoursStart,
        String quietHoursEnd,
        Boolean criticalBypassEnabled,
        Instant snoozeUntil,
        String emailLanguage) {

    public NotificationPreferences(long version, String zoneId, String digestTime,
            Map<Category, Channel> channels) {
        this(version, zoneId, digestTime, channels, null, null, null, null, null, null, null);
    }

    public enum Category {
        ASSIGNMENT, COMMENT, MENTION, CI_FAILURE, DEADLINE_RISK
    }

    public enum EmailMode {
        OFF, IMMEDIATE, DAILY
    }

    public record Channel(boolean inApp, EmailMode email) {}
}
