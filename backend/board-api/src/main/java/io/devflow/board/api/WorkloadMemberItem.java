package io.devflow.board.api;

import java.util.UUID;

/** Active non-DONE workload summary for one developer. */
public record WorkloadMemberItem(
        UUID assigneeId,
        String assigneeName,
        int taskCount,
        int storyPoints,
        int overdueCount,
        boolean overloaded) {
}
