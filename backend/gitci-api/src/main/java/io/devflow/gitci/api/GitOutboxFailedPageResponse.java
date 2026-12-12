package io.devflow.gitci.api;

import java.util.List;

/** Paginated list of FAILED Git domain event outbox rows scoped to a workspace. */
public record GitOutboxFailedPageResponse(
        List<GitOutboxFailedItem> items,
        int page,
        int size,
        long totalElements,
        int totalPages) {
}
