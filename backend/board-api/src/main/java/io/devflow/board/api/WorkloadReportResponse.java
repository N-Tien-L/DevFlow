package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Per-developer workload distribution and overload warning report for a board or sprint. */
public record WorkloadReportResponse(
        UUID boardId,
        UUID sprintId,
        Instant generatedAt,
        int maxTasksThreshold,
        int maxPointsThreshold,
        int totalActiveTasks,
        int totalActiveStoryPoints,
        int unassignedTaskCount,
        int unassignedStoryPoints,
        int unassignedOverdueCount,
        int overloadedMemberCount,
        List<WorkloadMemberItem> members) {

    public WorkloadReportResponse {
        members = members == null ? List.of() : List.copyOf(members);
    }
}
