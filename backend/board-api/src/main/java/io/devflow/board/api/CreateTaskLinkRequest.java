package io.devflow.board.api;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/** Request payload to create a directed same-board blocking link relative to the path task. */
public record CreateTaskLinkRequest(
        @NotNull TaskLinkDirection direction,
        @NotNull UUID targetTaskId) {
}
