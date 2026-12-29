package io.devflow.board.api;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/** Request payload required when completing an active sprint. */
public record CompleteSprintRequest(
        @NotNull(message = "unfinishedAction is required")
        SprintUnfinishedAction unfinishedAction,
        UUID targetSprintId) {
}
