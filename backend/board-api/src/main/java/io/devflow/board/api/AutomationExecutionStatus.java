package io.devflow.board.api;

/** Recorded outcome of an automation rule evaluation (T-075). */
public enum AutomationExecutionStatus {
    SUCCEEDED,
    FAILED,
    SKIPPED_DEPTH_LIMIT
}
