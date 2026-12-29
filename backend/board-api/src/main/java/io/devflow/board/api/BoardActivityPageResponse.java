package io.devflow.board.api;

import java.util.List;

/** Paginated list of Board or Task activity history items ordered newest first. */
public record BoardActivityPageResponse(
        List<BoardActivityItem> items,
        int page,
        int size,
        long totalElements,
        int totalPages) {
}
