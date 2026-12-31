package io.devflow.common.event;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * {@code ci.analysis_finished}: nothing more will come by itself for the failed run. Published by AI, consumed by
 * Notification, which has held back its alert until now. It holds no text of the analysis.
 *
 * @param pipelineId internal id of the failed run, also the aggregate of the event
 * @param taskIds    the linked tasks, never empty
 * @param result     {@code READY}, {@code TEAM_FIX}, {@code FAILED}, or the reason why there is no analysis
 * @param repeated   whether the previous run of the task and workflow failed in the same way, so nobody is told again
 */
public record CiAnalysisFinishedEvent(
        UUID workspaceId, UUID pipelineId, List<UUID> taskIds, String result, boolean repeated, Instant occurredAt)
        implements DevFlowEvent {

    public CiAnalysisFinishedEvent {
        Objects.requireNonNull(workspaceId, "workspaceId");
        Objects.requireNonNull(pipelineId, "pipelineId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        taskIds = List.copyOf(taskIds);
        if (taskIds.isEmpty()) throw new IllegalArgumentException("taskIds must not be empty");
        if (result == null || !result.matches("[A-Z_]{1,32}")) throw new IllegalArgumentException("Invalid result");
    }

    /** One id for each failed run. A new analysis that a person asked for sends no event. */
    public static UUID idFor(UUID pipelineId) {
        return UUID.nameUUIDFromBytes(("ci.analysis_finished:" + pipelineId).getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public String eventType() {
        return EventTypes.CI_ANALYSIS_FINISHED;
    }
}
