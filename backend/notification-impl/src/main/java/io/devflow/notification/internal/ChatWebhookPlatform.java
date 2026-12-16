package io.devflow.notification.internal;

import java.util.Locale;
import java.util.Optional;

/**
 * Chat providers supported by workspace webhook destinations. The persisted value is the enum name
 * ({@code SLACK}, {@code DISCORD}, {@code TEAMS}); configuration keys use {@link #configKey()}.
 */
public enum ChatWebhookPlatform {
    SLACK,
    DISCORD,
    TEAMS;

    /** Lower-case key used under {@code devflow.notification.webhooks.allowed-hosts}. */
    public String configKey() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Case-insensitive lookup; empty for an unknown provider. */
    public static Optional<ChatWebhookPlatform> of(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        for (ChatWebhookPlatform platform : values()) {
            if (platform.name().equals(normalized)) {
                return Optional.of(platform);
            }
        }
        return Optional.empty();
    }
}
