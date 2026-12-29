package io.devflow.board.api;

/** Aggregated count and caller participation flag for one emoji reaction on a comment. */
public record CommentReactionSummary(
        CommentReactionEmoji emoji,
        long count,
        boolean reactedByMe) {
}
