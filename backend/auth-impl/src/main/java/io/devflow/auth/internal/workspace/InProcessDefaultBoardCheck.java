package io.devflow.auth.internal.workspace;

import io.devflow.board.api.BoardApi;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Default board check of the monolith. Split Auth does not load it. */
@Component
class InProcessDefaultBoardCheck implements DefaultBoardCheck {

    private final BoardApi boardApi;

    InProcessDefaultBoardCheck(BoardApi boardApi) {
        this.boardApi = boardApi;
    }

    @Override
    public boolean isActiveBoard(UUID workspaceId, UUID boardId) {
        return boardApi.findBoard(boardId)
                .filter(board -> workspaceId.equals(board.workspaceId()) && !board.archived())
                .isPresent();
    }
}
