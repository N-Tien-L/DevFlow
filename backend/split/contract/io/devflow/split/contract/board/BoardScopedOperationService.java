package io.devflow.split.contract.board;

import io.devflow.split.contract.auth.AuthDecisionResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Frozen SPI for Board split read/write operations wired through scoped Auth adapters (tasks.md 5.3).
 *
 * <p>Invariants:
 * <ul>
 *   <li>Preflight Auth decision MUST complete before opening the local Board write transaction.</li>
 *   <li>Zero synchronous network calls may occur inside a Board {@code @Transactional} write.</li>
 *   <li>Expired/stale decisions, outsiders (IDOR), optimistic conflicts (409), and closed routes fail closed.</li>
 * </ul>
 */
public interface BoardScopedOperationService {

    BoardActionOutcome createTask(
            AuthDecisionResponse preflightDecision,
            Instant now,
            UUID workspaceId,
            UUID boardId,
            UUID columnId,
            String title,
            List<UUID> assigneeIds
    );

    BoardActionOutcome listBoardTasks(
            AuthDecisionResponse preflightDecision,
            Instant now,
            UUID workspaceId,
            UUID boardId
    );

    BoardActionOutcome moveTask(
            AuthDecisionResponse preflightDecision,
            Instant now,
            UUID workspaceId,
            UUID taskId,
            UUID targetColumnId,
            long expectedVersion
    );

    BoardActionOutcome attemptClosedOperation(
            AuthDecisionResponse preflightDecision,
            Instant now,
            String method,
            String path
    );
}
