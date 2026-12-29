package io.devflow.board.api;

import java.util.List;

/** Deterministic page of workspace-wide search results. */
public record WorkspaceTaskSearchPageResponse(
        List<WorkspaceTaskSearchItem> items,
        int page,
        int size,
        long totalElements,
        int totalPages) {
    public WorkspaceTaskSearchPageResponse {
        items = List.copyOf(items);
    }
}
