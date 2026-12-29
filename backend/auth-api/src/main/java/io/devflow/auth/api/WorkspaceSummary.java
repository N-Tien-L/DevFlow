package io.devflow.auth.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Summary view of a workspace and the current user's membership role within it.
 *
 * @param defaultBoardId optional soft default-board hint (nullable; callers must verify the board is active
 *                       before opening it)
 */
public record WorkspaceSummary(
        UUID id,
        String name,
        String slug,
        String role,
        Instant createdAt,
        UUID defaultBoardId
) {
    /** Backward-compatible 5-arg constructor for existing callers and test doubles. */
    public WorkspaceSummary(UUID id, String name, String slug, String role, Instant createdAt) {
        this(id, name, slug, role, createdAt, null);
    }
}
