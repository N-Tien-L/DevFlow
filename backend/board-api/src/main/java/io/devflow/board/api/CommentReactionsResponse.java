package io.devflow.board.api;

import java.util.List;
import java.util.UUID;

/** Updated aggregated reactions for one comment returned after a reaction mutation. */
public record CommentReactionsResponse(
        UUID taskId,
        UUID commentId,
        List<CommentReactionSummary> reactions) {

    public CommentReactionsResponse {
        reactions = reactions == null ? List.of() : List.copyOf(reactions);
    }
}
