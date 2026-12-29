package io.devflow.board.internal;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Records committed task and comment outcomes independently of HTTP status and STOMP delivery. */
@Component
class BoardTaskMutationMetrics {

    enum Operation { ARCHIVE, RESTORE, EDIT, DELETE }

    enum Outcome { CHANGED, NO_OP }

    private static final Logger log = LoggerFactory.getLogger(BoardTaskMutationMetrics.class);
    private final ObjectProvider<MeterRegistry> registries;

    BoardTaskMutationMetrics(ObjectProvider<MeterRegistry> registries) {
        this.registries = registries;
    }

    void afterCommit(Operation operation, Outcome outcome) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    MeterRegistry registry = registries.getIfAvailable();
                    if (registry != null) {
                        registry.counter("devflow.board.task.mutations",
                                "operation", operation.name().toLowerCase(Locale.ROOT),
                                "outcome", outcome.name().toLowerCase(Locale.ROOT)).increment();
                    }
                } catch (RuntimeException exception) {
                    log.warn("Board mutation metric failed operation={} correlationId={} exceptionType={}",
                            operation, BoardRequestContext.correlationId(), exception.getClass().getSimpleName());
                }
            }
        });
    }
}
