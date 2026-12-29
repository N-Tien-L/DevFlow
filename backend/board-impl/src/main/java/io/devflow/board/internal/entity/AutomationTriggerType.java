package io.devflow.board.internal.entity;

/** Supported trigger types for board automation rules (T-075). */
public enum AutomationTriggerType {
    TASK_CREATED,
    TASK_MOVED_TO_COLUMN,
    TASK_MOVED_TO_CATEGORY,
    TASK_PRIORITY_CHANGED,
    TASK_ASSIGNED,
    CHECKLIST_COMPLETED
}
