package io.devflow.board.api;

import java.util.UUID;

/** Per-task outcome entry returned by {@link BoardBulkActionResponse}. */
public record BulkTaskItemResult(
        UUID taskId,
        BulkTaskOutcomeStatus status,
        String errorCode,
        String message) {

    public static BulkTaskItemResult succeeded(UUID taskId) {
        return new BulkTaskItemResult(taskId, BulkTaskOutcomeStatus.SUCCEEDED, null, null);
    }

    public static BulkTaskItemResult failed(UUID taskId, String errorCode, String message) {
        return new BulkTaskItemResult(taskId, BulkTaskOutcomeStatus.FAILED, errorCode, message);
    }
}
