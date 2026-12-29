package io.devflow.board.internal.repository;

import java.util.UUID;

/** Batched active open-blocker count projection per dependent task. */
public record TaskBlockedCountRow(UUID taskId, long blockedByCount) {
}
