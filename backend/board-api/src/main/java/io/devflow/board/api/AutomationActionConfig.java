package io.devflow.board.api;

import java.util.UUID;

/** Typed action parameters for a board automation rule (T-075). */
public record AutomationActionConfig(
        UUID columnId,
        TaskPriority priority,
        UUID assigneeId,
        UUID labelId,
        String content) {

    public static AutomationActionConfig empty() {
        return new AutomationActionConfig(null, null, null, null, null);
    }
}
