package io.devflow.split;

import io.devflow.board.api.BoardMutationMessage;
import io.devflow.board.internal.BoardAutomationEngine;
import io.devflow.split.board.BoardGitEventConsumer;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import java.sql.SQLException;
import org.slf4j.MDC;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs a Git delivery in one Spring transaction. The move, its receipt and everything its rules change commit
 * together, so an event that is delivered again finds the receipt and starts no rule.
 */
final class BoardGitRules implements BoardGitEventConsumer.Automation {
    private static final int TIMEOUT_SECONDS = 10;

    private final TransactionTemplate transaction;
    private final BoardAutomationEngine engine;
    private final BoardJobAccess access;

    BoardGitRules(PlatformTransactionManager transactions, BoardAutomationEngine engine, BoardJobAccess access) {
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setTimeout(TIMEOUT_SECONDS);
        this.engine = engine;
        this.access = access;
    }

    @Override
    public ConsumerDeliveryOutcome deliver(SplitEventEnvelope event, BoardGitEventConsumer.Delivery delivery)
            throws SQLException {
        try (var correlation = MDC.putCloseable("correlationId", event.correlationId().toString())) {
            return access.withRuleAssignees(event.workspaceId(), event.aggregateId(), () -> transaction.execute(status -> {
                try {
                    return delivery.run();
                } catch (SQLException failed) {
                    throw new FailedDelivery(failed);
                }
            }));
        } catch (FailedDelivery failed) {
            throw (SQLException) failed.getCause();
        }
    }

    @Override
    public void moved(BoardMutationMessage move) {
        engine.onTaskMovedByGit(move.data().taskId(), move.data().sourceColumnId(), move.data().destinationColumnId());
    }

    private static final class FailedDelivery extends RuntimeException {
        FailedDelivery(SQLException cause) {
            super(cause);
        }
    }
}
