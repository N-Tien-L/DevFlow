package io.devflow.board.api;

import java.time.Instant;
import java.util.UUID;

/** Recent automation execution log entry returned by the Board REST API (T-075). */
public record BoardAutomationExecutionResponse(
        UUID id,
        UUID boardId,
        UUID ruleId,
        String ruleName,
        UUID triggerTaskId,
        int depth,
        AutomationExecutionStatus status,
        String reason,
        Instant executedAt) {
}
