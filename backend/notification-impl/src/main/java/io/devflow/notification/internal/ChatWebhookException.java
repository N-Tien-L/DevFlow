package io.devflow.notification.internal;

import java.util.Map;

/**
 * URL-free failure raised by the chat webhook pipeline.
 *
 * <p>The webhook URL is the credential (design D5), so no message, cause or stack trace produced here
 * may contain the URL, its path, its ciphertext or the encryption key. The stable client-facing
 * {@code ProblemDetail} code travels through {@link NotificationException#code()}, so the module keeps
 * one error mechanism (T-063 Task 2.4).
 */
class ChatWebhookException extends NotificationException {
    static final String TARGET_BLOCKED = "WEBHOOK_TARGET_BLOCKED";
    static final String SECRET_UNAVAILABLE = "WEBHOOK_SECRET_STORAGE_UNAVAILABLE";
    static final String SECRET_UNREADABLE = "WEBHOOK_SECRET_UNREADABLE";
    static final String INVALID_REQUEST = "INVALID_WEBHOOK_REQUEST";

    private final Map<String, String> errors;

    ChatWebhookException(int status, String code, String message) {
        this(status, code, message, Map.of());
    }

    ChatWebhookException(int status, String code, String message, Map<String, String> errors) {
        super(status, code, message);
        this.errors = errors == null ? Map.of() : Map.copyOf(errors);
    }

    /** Per-field client messages; every value is a fixed sentence, never the rejected input. */
    Map<String, String> errors() {
        return errors;
    }
}
