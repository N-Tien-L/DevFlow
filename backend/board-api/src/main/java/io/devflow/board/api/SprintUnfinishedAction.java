package io.devflow.board.api;

/** Disposition chosen for active non-DONE tasks when completing an active sprint. */
public enum SprintUnfinishedAction {
    MOVE_TO_BACKLOG,
    MOVE_TO_NEXT_SPRINT
}
