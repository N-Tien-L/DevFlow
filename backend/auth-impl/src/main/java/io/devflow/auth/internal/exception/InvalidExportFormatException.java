package io.devflow.auth.internal.exception;

/** Audit export format is not supported (only {@code csv} and {@code json} are). */
public class InvalidExportFormatException extends RuntimeException {
    public InvalidExportFormatException(String message) {
        super(message);
    }
}
