package io.devflow.auth.internal.exception;

/** Audit list/export filter is missing or invalid (T-064). */
public class InvalidAuditFilterException extends RuntimeException {
    public InvalidAuditFilterException(String message) {
        super(message);
    }
}
