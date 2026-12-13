package io.devflow.board.api;

/** Supported actions for board automation rules (T-075). */
public enum AutomationActionType {
    MOVE_TO_COLUMN,
    SET_PRIORITY,
    ASSIGN_USER,
    ADD_LABEL,
    ADD_COMMENT
}
