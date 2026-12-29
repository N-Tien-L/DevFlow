package io.devflow.board.api;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/** Request payload for assigning or removing tasks on a sprint. */
public record AssignSprintTasksRequest(
        @NotEmpty(message = "taskIds must not be empty")
        @Size(max = 200, message = "At most 200 tasks may be updated at once")
        List<@NotNull(message = "taskId must not be null") UUID> taskIds) {
}
