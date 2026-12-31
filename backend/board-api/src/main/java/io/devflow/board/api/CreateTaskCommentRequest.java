package io.devflow.board.api;

import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;

/**
 * Plain-text comment submitted by the authenticated task viewer.
 *
 * <p>{@code mentions} is optional so content-only clients keep working. Each selection carries the mentioned user id
 * and the UTF-16 start/end offsets of the visible {@code @name} token inside the submitted text; Board validates and
 * persists only ranges that wrap an {@code @} token in the sanitized content.
 *
 * <p>{@code attachmentIds} names at most ten confirmed files that the author uploaded to this task. With at least one,
 * {@code content} may be blank. The service checks both, so that each refusal has its own code.
 */
public record CreateTaskCommentRequest(
        String content,
        @Valid List<MentionSelection> mentions,
        List<UUID> attachmentIds) {

    public CreateTaskCommentRequest(String content, List<MentionSelection> mentions) {
        this(content, mentions, null);
    }

    /** One mention range selected in the client editor. */
    public record MentionSelection(UUID userId, int start, int end) {}
}
