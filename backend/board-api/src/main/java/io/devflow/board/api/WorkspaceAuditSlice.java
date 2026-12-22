package io.devflow.board.api;

import java.util.List;

/** Bounded slice of projected Board audit items returned by {@link BoardApi#findWorkspaceAuditSlice} (T-064). */
public record WorkspaceAuditSlice(
        List<BoardAuditProjectionItem> items,
        boolean hasMore
) {
    public WorkspaceAuditSlice {
        items = items == null ? List.of() : List.copyOf(items);
    }

    public static WorkspaceAuditSlice empty() {
        return new WorkspaceAuditSlice(List.of(), false);
    }
}
