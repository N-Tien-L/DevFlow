package io.devflow.notification.internal;

import java.util.Locale;
import java.util.Optional;

/**
 * Event families a workspace chat destination can subscribe to (design D9, D10).
 *
 * <p>The persisted value is the enum name and matches the
 * {@code chat_webhook_destination_events.event_type} CHECK constraint; {@link #wireType()} is the
 * domain-event name recorded on {@code chat_webhook_deliveries.event_type}. A {@code TEST} sample
 * message is a delivery concern only, so it is not a family.
 */
public enum ChatWebhookEventFamily {
    CI_FAILURE("ci.task_failed", "CI failure"),
    PR_OPENED("git.pr_opened", "Pull request opened"),
    PR_MERGED("git.pr_merged", "Pull request merged"),
    DEADLINE_RISK("risk.deadline_flagged", "Deadline risk");

    private final String wireType;
    private final String label;

    ChatWebhookEventFamily(String wireType, String label) {
        this.wireType = wireType;
        this.label = label;
    }

    /** Domain-event name stored on deliveries. */
    public String wireType() {
        return wireType;
    }

    /** Human-readable family name used in rendered messages. */
    public String label() {
        return label;
    }

    /** Case-insensitive lookup; empty for an unknown or blank value. */
    public static Optional<ChatWebhookEventFamily> of(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        for (ChatWebhookEventFamily family : values()) {
            if (family.name().equals(normalized)) {
                return Optional.of(family);
            }
        }
        return Optional.empty();
    }
}
