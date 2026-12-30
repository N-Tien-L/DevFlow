package io.devflow.board.internal.repository;

import java.time.Instant;
import java.util.UUID;

/** When a task last moved to a done column. */
public record TaskCompletionRow(UUID taskId, Instant completedAt) {
}
