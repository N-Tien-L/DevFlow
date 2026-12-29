package io.devflow.split;

import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.workspace.DefaultBoardCheck;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Asks Board with one signed read about the default board, for workspace settings only. */
final class BoardReadsDefaultBoardCheck implements DefaultBoardCheck {

    private static final Logger log = LoggerFactory.getLogger(BoardReadsDefaultBoardCheck.class);
    private static final Duration LONGEST_WAIT = Duration.ofSeconds(1);
    /** Time left for Auth to answer when Board does not. */
    private static final Duration ANSWER_MARGIN = Duration.ofMillis(400);

    private final ScopedReads reads;
    private final Supplier<Instant> requestDeadline;
    private final AuthMetrics metrics;

    BoardReadsDefaultBoardCheck(ScopedReads reads, Supplier<Instant> requestDeadline, AuthMetrics metrics) {
        this.reads = reads;
        this.requestDeadline = requestDeadline;
        this.metrics = metrics;
    }

    @Override
    public boolean isActiveBoard(UUID workspaceId, UUID boardId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Auth must not call Board inside a transaction");
        }
        Instant now = Instant.now();
        Instant latest = requestDeadline.get();
        if (!latest.isAfter(now.plus(ANSWER_MARGIN))) {
            throw unavailable("no time left");
        }
        Duration left = Duration.between(now, latest).minus(ANSWER_MARGIN);
        String answer;
        try {
            answer = reads.get("board", "default-board/" + workspaceId + "/" + boardId,
                    left.compareTo(LONGEST_WAIT) < 0 ? left : LONGEST_WAIT);
        } catch (IllegalStateException failed) {
            throw unavailable("no answer");
        }
        return switch (answer) {
            case "true" -> true;
            case "false" -> false;
            default -> throw unavailable("unexpected answer");
        };
    }

    /** Settings hide the default board then, so without this an outage or a wrong key would go unnoticed. */
    private BoardUnavailableException unavailable(String reason) {
        log.warn("The default board could not be checked with Board: {}", reason);
        metrics.defaultBoardUnavailable();
        return new BoardUnavailableException();
    }
}
