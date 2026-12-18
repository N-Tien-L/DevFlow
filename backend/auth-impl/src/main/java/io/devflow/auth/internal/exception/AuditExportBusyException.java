package io.devflow.auth.internal.exception;

import org.springframework.http.HttpStatus;

/** Audit export admission control rejected the request (per-user 429 or global 503). */
public class AuditExportBusyException extends RuntimeException {
    private final HttpStatus status;
    private final long retryAfterSeconds;

    public AuditExportBusyException(HttpStatus status, String message, long retryAfterSeconds) {
        super(message);
        this.status = status;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
