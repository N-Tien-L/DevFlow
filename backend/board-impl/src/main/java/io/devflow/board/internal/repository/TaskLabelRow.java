package io.devflow.board.internal.repository;

import java.util.UUID;

/** Projection of one label attached to a task, fetched in batches for task pages. */
public record TaskLabelRow(
        UUID taskId,
        UUID labelId,
        String name,
        String color) {
}