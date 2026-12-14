package io.devflow.board.internal.repository;

import io.devflow.board.api.CommentReactionEmoji;
import java.util.UUID;

/** Batch-aggregated reaction count and caller flag per (commentId, emoji). */
public record CommentReactionAggregateRow(
        UUID commentId,
        CommentReactionEmoji emoji,
        long count,
        long viewerCount) {
}
