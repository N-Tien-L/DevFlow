package io.devflow.auth.internal.workspace;

import io.devflow.board.api.BoardApi;
import io.devflow.board.api.WorkspaceAuditSlice;
import io.devflow.board.api.WorkspaceAuditSliceQuery;
import org.springframework.stereotype.Component;

/** Board rows of the monolith. Split Auth does not load it. */
@Component
class InProcessBoardAuditSource implements BoardAuditSource {

    private final BoardApi boardApi;

    InProcessBoardAuditSource(BoardApi boardApi) {
        this.boardApi = boardApi;
    }

    @Override
    public WorkspaceAuditSlice read(WorkspaceAuditSliceQuery query) {
        return boardApi.findWorkspaceAuditSlice(query);
    }

    @Override
    public boolean remote() {
        return false;
    }
}
