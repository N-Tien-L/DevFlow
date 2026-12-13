package io.devflow.board.internal.entity;

/** Outcome status recorded for each board automation rule evaluation (T-075). */
public enum AutomationExecutionStatus {
    SUCCEEDED,
    FAILED,
    SKIPPED_DEPTH_LIMIT
}
