package io.devflow.board.api;

import java.time.Instant;
import java.util.UUID;

/** Privacy-safe comment excerpt exposed read-only to other modules (never contains email). */
public record TaskCommentExcerpt(
        UUID id,
        String authorDisplayName,
        String content,
        Instant createdAt) {
}
