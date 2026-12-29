package io.devflow.auth.api;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Paginated response for {@code GET /api/v1/audit-logs} (T-064).
 *
 * @param items            up to 50 items ordered newest-first by {@code (occurredAt DESC, source ASC, sourceLocalId DESC)}
 * @param page             0-based page index ({@code 0..199})
 * @param size             page size (50)
 * @param hasNext          true only when {@code page < 199} and another matching item exists within {@code cutoff}
 * @param pageLimitReached true when {@code page == 199} and matching items exist beyond row 10,000
 * @param cutoff           microsecond-precision UTC instant bounding the query
 */
public record AuditLogPageResponse(
        List<AuditLogItem> items,
        int page,
        int size,
        boolean hasNext,
        boolean pageLimitReached,
        Instant cutoff
) {
    public AuditLogPageResponse {
        items = items == null ? List.of() : List.copyOf(items);
        Objects.requireNonNull(cutoff, "cutoff must not be null");
    }
}
