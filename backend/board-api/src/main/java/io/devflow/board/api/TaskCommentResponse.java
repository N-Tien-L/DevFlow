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
        Instant updatedAt) {

    public TaskCommentResponse {
        mentions = mentions == null ? List.of() : List.copyOf(mentions);
    }
}
