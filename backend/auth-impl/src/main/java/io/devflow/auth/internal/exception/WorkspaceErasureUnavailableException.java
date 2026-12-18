package io.devflow.auth.internal.exception;

/**
 * A required workspace erasure participant failed, did not acknowledge exactly once, or a lock/outbox operation
 * timed out. Carries no cause on purpose so {@code DatabaseBusyExceptionResolver} cannot mask the 503 code.
 */
public class WorkspaceErasureUnavailableException extends RuntimeException {
    public WorkspaceErasureUnavailableException() {
        super("Workspace erasure is temporarily unavailable. Please retry shortly.");
    }
}
