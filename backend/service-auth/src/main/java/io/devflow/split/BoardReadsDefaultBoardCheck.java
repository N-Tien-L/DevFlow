package io.devflow.split;

import io.devflow.auth.internal.workspace.DefaultBoardCheck;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** The only call from Auth to Board: one signed read, for workspace settings only. */
final class BoardReadsDefaultBoardCheck implements DefaultBoardCheck {

    private static final Duration LONGEST_WAIT = Duration.ofSeconds(1);
    /** Time left for Auth to answer when Board does not. */
    private static final Duration ANSWER_MARGIN = Duration.ofMillis(400);

    private final ScopedReads reads;
    private final Supplier<Instant> requestDeadline;

    BoardReadsDefaultBoardCheck(ScopedReads reads, Supplier<Instant> requestDeadline) {
        this.reads = reads;
        this.requestDeadline = requestDeadline;
    }

    @Override
    public boolean isActiveBoard(UUID workspaceId, UUID boardId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Auth must not call Board inside a transaction");
        }
        Instant now = Instant.now();
        Instant latest = requestDeadline.get();
        if (!latest.isAfter(now.plus(ANSWER_MARGIN))) {
            throw new BoardUnavailableException();
        }
        Duration left = Duration.between(now, latest).minus(ANSWER_MARGIN);
        String answer;
        try {
            answer = reads.get("board", "default-board/" + workspaceId + "/" + boardId,
                    left.compareTo(LONGEST_WAIT) < 0 ? left : LONGEST_WAIT);
        } catch (IllegalStateException unavailable) {
            throw new BoardUnavailableException();
        }
        return switch (answer) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new BoardUnavailableException();
        };
    }
}
