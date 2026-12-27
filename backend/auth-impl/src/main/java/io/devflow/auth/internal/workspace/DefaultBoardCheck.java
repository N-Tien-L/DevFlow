package io.devflow.auth.internal.workspace;

import io.devflow.auth.internal.exception.AuthProblemException;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/**
 * Asks Board whether a board can be the default of a workspace. The monolith asks in process, split Auth through a
 * signed read, so never call this inside a transaction.
 */
public interface DefaultBoardCheck {

    /**
     * Returns whether the workspace has this board and the board is not archived.
     *
     * @throws BoardUnavailableException Board gave no usable answer
     */
    boolean isActiveBoard(UUID workspaceId, UUID boardId);

    /** The stored default board if it can still be shown, otherwise {@code null}, also when Board is unavailable. */
    default UUID visibleDefault(UUID workspaceId, UUID storedBoardId) {
        try {
            return storedBoardId != null && isActiveBoard(workspaceId, storedBoardId) ? storedBoardId : null;
        } catch (BoardUnavailableException unavailable) {
            return null;
        }
    }

    /** HTTP 503: the default board could not be checked, so nothing was saved. */
    class BoardUnavailableException extends AuthProblemException {
        public BoardUnavailableException() {
            super(HttpStatus.SERVICE_UNAVAILABLE, "BOARD_UNAVAILABLE",
                    "The default board cannot be checked right now. Please try again.");
        }
    }
}
