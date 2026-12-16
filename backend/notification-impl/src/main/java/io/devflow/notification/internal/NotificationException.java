package io.devflow.notification.internal;

public class NotificationException extends RuntimeException {
    static final class InvalidZone extends NotificationException {
        InvalidZone() {
            super(400, "Choose a valid IANA time zone.");
        }
    }

    private final int status;
    private final Long retryAfter;
    private final String code;

    public NotificationException(int status, String message) { this(status, (String) null, message, null); }

    public NotificationException(int status, String message, Long retryAfter) {
        this(status, null, message, retryAfter);
    }

    /**
     * T-063 (design D5/D7): an optional explicit {@code ProblemDetail} code. When it is {@code null}
     * the handler keeps deriving the code from the HTTP status, so every existing notification error
     * code stays byte-identical ({@code INVALID_NOTIFICATION_REQUEST}, {@code AUTHENTICATION_REQUIRED},
     * {@code NOTIFICATION_NOT_FOUND}, {@code NOTIFICATION_PREFERENCES_CONFLICT},
     * {@code NOTIFICATION_RATE_LIMITED}, {@code NOTIFICATION_UNAVAILABLE}).
     */
    public NotificationException(int status, String code, String message) {
        this(status, code, message, null);
    }

    public NotificationException(int status, String code, String message, Long retryAfter) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfter = retryAfter;
    }

    public int status() { return status; }
    public Long retryAfter() { return retryAfter; }
    /** Explicit client-facing problem code, or {@code null} to derive it from {@link #status()}. */
    public String code() { return code; }
}
