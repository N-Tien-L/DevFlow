package io.devflow.ai.internal;

/**
 * Thrown when an AI workspace write is attempted without an unambiguous, granted workspace lifecycle lease
 * (Pattern C {@code workspace.write_access_requested}). Callers must let this propagate to roll back the
 * surrounding transaction; the workspace may be mid-erasure.
 */
public class AiWorkspaceWriteDeniedException extends RuntimeException {

    AiWorkspaceWriteDeniedException() {
        super("Workspace write access is unavailable.");
    }
}
