package io.devflow.gitci.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The CI failures of the repositories connected to a board, one row per group, the latest first. */
public record CiBoardFailureGroups(List<Item> items, boolean hasMore, int repositoryCount) {
    /** @param failureId the latest failed run of the row; a failure without a group is a row of its own */
    public record Item(UUID groupId, UUID failureId, UUID pipelineId, String label, String repositoryName, long count,
                       Instant latestAt, String runUrl, String branch, List<UUID> taskIds, boolean hasTeamFix,
                       Instant fixedAt) {
    }
}
