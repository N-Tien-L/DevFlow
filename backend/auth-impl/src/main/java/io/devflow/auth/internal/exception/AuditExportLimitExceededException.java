package io.devflow.auth.internal.exception;

/** Audit export exceeded the 10,000 row or 8 MiB UTF-8 buffer cap. */
public class AuditExportLimitExceededException extends RuntimeException {
    public AuditExportLimitExceededException(String message) {
        super(message);
    }
}
