package io.devflow.board.api;

import java.util.UUID;

/** Label reference embedded in task and column task-list responses. */
public record TaskLabelResponse(
        UUID id,
        String name,
        String color) {
}