package io.devflow.board.api;

import java.util.List;

/** Deterministic page of the caller's assignments across authorized workspaces. */
public record MyTaskPageResponse(
        List<MyTaskItem> items,
        int page,
        int size,
        long totalElements,
        int totalPages) {
    public MyTaskPageResponse {
        items = List.copyOf(items);
    }
}
