package io.devflow.auth.internal.exception;

/** Export received a parameter that is only valid on the list endpoint (e.g. {@code page}). */
public class InvalidExportParameterException extends RuntimeException {
    public InvalidExportParameterException(String message) {
        super(message);
    }
}
