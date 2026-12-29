package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A page of archived cards and whether the parent board permits restoration. */
public record ArchivedTaskPageResponse(
        List<Item> items, int page, int size, long totalElements, int totalPages, boolean restoreAllowed) {

    public record Item(UUID id, String taskKey, UUID columnId, String title, Instant archivedAt, long version) {
    }
}
