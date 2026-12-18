package io.devflow.gitci.internal;

/**
 * Thrown when a Git/CI write is attempted without an unambiguous, granted workspace lifecycle lease
 * (Pattern C {@code workspace.write_access_requested}). Callers must let this propagate to roll back
 * the surrounding transaction; the workspace may be mid-erasure.
 */
final class WorkspaceWriteDeniedException extends RuntimeException {
    WorkspaceWriteDeniedException() {
        super("Workspace write access is unavailable.");
    }
}
