package io.devflow.auth.internal.exception;

/** Confirmation name did not exactly match the stored NFC workspace name (T-064). */
public class WorkspaceNameMismatchException extends RuntimeException {
    public WorkspaceNameMismatchException(String message) {
        super(message);
    }
}
