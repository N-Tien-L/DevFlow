package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record TaskCommentResponse(
        UUID id,
        UUID taskId,
        UUID authorId,
        String content,
        List<TaskCommentMention> mentions,
        Instant createdAt,
        Instant updatedAt,
        Instant editedAt,
        long version,
        List<CommentReactionSummary> reactions) {

    public TaskCommentResponse {
        mentions = mentions == null ? List.of() : List.copyOf(mentions);
        reactions = reactions == null ? List.of() : List.copyOf(reactions);
    }

    public TaskCommentResponse(
            UUID id,
            UUID taskId,
            UUID authorId,
            String content,
            List<TaskCommentMention> mentions,
            Instant createdAt,
            Instant updatedAt,
            Instant editedAt,
            long version) {
        this(id, taskId, authorId, content, mentions, createdAt, updatedAt, editedAt, version, List.of());
    }
}
