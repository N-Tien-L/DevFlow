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
        List<CommentReactionSummary> reactions,
        List<TaskAttachmentResponse> attachments) {

    /** Stands for the text of a comment that only holds files, where a blank text would read as a missing comment. */
    public static final String FILES_ONLY_TEXT = "Attached files";

    public TaskCommentResponse {
        mentions = mentions == null ? List.of() : List.copyOf(mentions);
        reactions = reactions == null ? List.of() : List.copyOf(reactions);
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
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
        this(id, taskId, authorId, content, mentions, createdAt, updatedAt, editedAt, version, List.of(), List.of());
    }
}
