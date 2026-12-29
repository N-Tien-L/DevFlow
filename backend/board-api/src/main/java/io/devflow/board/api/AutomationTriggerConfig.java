package io.devflow.board.api;

import java.util.UUID;

/** Typed trigger parameters for a board automation rule (T-075). */
public record AutomationTriggerConfig(
        UUID columnId,
        ColumnStatusCategory statusCategory,
        TaskPriority priority,
        UUID assigneeId) {

    public static AutomationTriggerConfig empty() {
        return new AutomationTriggerConfig(null, null, null, null);
    }
}
