package io.devflow.board.internal;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Low-cardinality Micrometer counters for saved board filter presets and bulk task actions (T-068). */
@Component
public class BoardListAndBulkMetrics {

    private static final Logger log = LoggerFactory.getLogger(BoardListAndBulkMetrics.class);

    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    public BoardListAndBulkMetrics(ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.meterRegistryProvider = meterRegistryProvider;
    }

    public void recordFilterPreset(String action, String scope, String outcome) {
        incrementFilterPreset(action, scope, outcome);
    }

    public void recordFilterPresetAfterCommit(String action, String scope, String outcome) {
        runAfterCommit(() -> incrementFilterPreset(action, scope, outcome));
    }

    public void recordBulkAction(String action, String outcome) {
        incrementBulkAction(action, outcome);
    }

    public void recordBulkActionAfterCommit(String action, String outcome, int succeededCount, int failedCount) {
        runAfterCommit(() -> {
            incrementBulkAction(action, outcome);
            if (succeededCount > 0) {
                incrementBulkItems(action, "succeeded", succeededCount);
            }
            if (failedCount > 0) {
                incrementBulkItems(action, "failed", failedCount);
            }
        });
    }

    private void runAfterCommit(Runnable callback) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            callback.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                callback.run();
            }
        });
    }

    private void incrementFilterPreset(String action, String scope, String outcome) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry == null) {
            return;
        }
        try {
            registry.counter("devflow.board.filter_presets",
                    "action", action, "scope", scope, "outcome", outcome).increment();
        } catch (RuntimeException exception) {
            log.warn("Filter preset metric failed action={} exceptionType={}",
                    action, exception.getClass().getSimpleName());
        }
    }

    private void incrementBulkAction(String action, String outcome) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry == null) {
            return;
        }
        try {
            registry.counter("devflow.board.bulk_actions",
                    "action", action, "outcome", outcome).increment();
        } catch (RuntimeException exception) {
            log.warn("Bulk action metric failed action={} exceptionType={}",
                    action, exception.getClass().getSimpleName());
        }
    }

    private void incrementBulkItems(String action, String outcome, int count) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry == null) {
            return;
        }
        try {
            registry.counter("devflow.board.bulk_actions.items",
                    "action", action, "outcome", outcome).increment(count);
        } catch (RuntimeException exception) {
            log.warn("Bulk action item metric failed action={} exceptionType={}",
                    action, exception.getClass().getSimpleName());
        }
    }
}
