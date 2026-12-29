package io.devflow.board.api;

import java.time.Instant;
import java.util.UUID;

/** Board automation rule representation returned by the Board REST API (T-075). */
public record BoardAutomationRuleResponse(
        UUID id,
        UUID boardId,
        String name,
        boolean enabled,
        AutomationTriggerType triggerType,
        AutomationTriggerConfig triggerConfig,
        AutomationActionType actionType,
        AutomationActionConfig actionConfig,
        UUID createdBy,
        Instant createdAt,
        Instant updatedAt) {
}
