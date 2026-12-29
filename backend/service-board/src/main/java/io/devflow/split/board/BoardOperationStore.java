package io.devflow.split.board;

import io.devflow.split.contract.board.BoardActionOutcome;
import io.devflow.split.contract.board.BoardTransactionPhase;
import java.util.List;
import java.util.UUID;

/**
 * Local Board persistence port shared by {@link BoardSplitJdbcStore} and the in-memory SPI store.
 */
interface BoardOperationStore {

    BoardActionOutcome createTask(
            UUID workspaceId,
            UUID boardId,
            UUID columnId,
            String title,
            List<UUID> assigneeIds,
            List<BoardTransactionPhase> observedPhases
    );

    BoardActionOutcome listBoardTasks(
            UUID workspaceId,
            UUID boardId,
            List<BoardTransactionPhase> observedPhases
    );

    BoardActionOutcome moveTask(
            UUID workspaceId,
            UUID taskId,
            UUID targetColumnId,
            long expectedVersion,
            List<BoardTransactionPhase> observedPhases
    );
}
