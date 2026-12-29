package io.devflow.notification.internal;

/**
 * Thrown when a Notification workspace write is attempted without an unambiguous, granted workspace
 * lifecycle lease (Pattern C {@code workspace.write_access_requested}). Callers must let this propagate to
 * roll back the surrounding transaction; the workspace may be mid-erasure.
 */
final class NotificationWorkspaceWriteDeniedException extends RuntimeException {
    NotificationWorkspaceWriteDeniedException() {
        super("Workspace write access is unavailable.");
    }
}
