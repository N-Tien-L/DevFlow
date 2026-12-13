package io.devflow.board.api;

import java.util.List;

/** Task attachments together with workspace storage usage and configured limits (T-067). */
public record TaskAttachmentListResponse(
        List<TaskAttachmentResponse> items,
        long workspaceUsedBytes,
        long workspaceQuotaBytes,
        long maxFileBytes,
        int maxAttachmentsPerTask) {

    public TaskAttachmentListResponse {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
