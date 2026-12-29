package io.devflow.ai.internal.ci;

import io.devflow.ai.api.CiFailureSummary;
import java.util.Optional;
import java.util.UUID;

/**
 * The stored summary of one exact failed attempt in one workspace. The task routes need no other row, so a process
 * that holds the AI tables without JPA can supply it.
 */
@FunctionalInterface
public interface StoredCiSummaries {
    Optional<CiFailureSummary> find(UUID workspaceId, String pipelineId);
}
