package io.devflow.board.api;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Read-only task fields plus bounded newest-first comment excerpts ({@code createdAt DESC, id DESC})
 * scoped to one workspace, exposed through {@link BoardApi#findTaskCommentThread}.
 */
public record TaskCommentThread(
        UUID taskId,
        UUID workspaceId,
        UUID boardId,
        String title,
        String description,
        String status,
        boolean active,
        int totalCommentCount,
        boolean truncated,
        List<TaskCommentExcerpt> comments) {

    public static final int MAX_COMMENTS = 200;

    public TaskCommentThread {
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        Objects.requireNonNull(boardId, "boardId must not be null");
        comments = comments == null ? List.of() : List.copyOf(comments);
    }
}
