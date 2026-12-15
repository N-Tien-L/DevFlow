package io.devflow.board.api;

import jakarta.validation.constraints.NotNull;

/** Request payload to add an allowlisted emoji reaction to a task comment. */
public record AddCommentReactionRequest(
        @NotNull(message = "emoji is required.") CommentReactionEmoji emoji) {
}
