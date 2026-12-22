package io.devflow.board.internal.repository;

import java.util.UUID;

/** Flat projection of one task assignee row for batched card reads. */
public record TaskAssigneeRow(UUID taskId, UUID userId) {
}
