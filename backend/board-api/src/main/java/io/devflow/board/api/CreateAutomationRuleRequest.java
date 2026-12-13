package io.devflow.board.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Request payload to create a board automation rule (T-075). */
public record CreateAutomationRuleRequest(
        @NotBlank @Size(max = 120) String name,
        Boolean enabled,
        @NotNull AutomationTriggerType triggerType,
        AutomationTriggerConfig triggerConfig,
        @NotNull AutomationActionType actionType,
        AutomationActionConfig actionConfig) {
}
