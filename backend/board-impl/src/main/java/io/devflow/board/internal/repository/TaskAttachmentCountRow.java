package io.devflow.board.internal.repository;

import java.util.UUID;

/** Projection for batched READY attachment counts per task. */
public record TaskAttachmentCountRow(UUID taskId, long count) {
}
