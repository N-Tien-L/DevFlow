package io.devflow.board.internal;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Low-cardinality Micrometer counters for checklist and watcher mutations (T-065). */
@Component
public class TaskChecklistMetrics {

    private static final Logger log = LoggerFactory.getLogger(TaskChecklistMetrics.class);

    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    public TaskChecklistMetrics(ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.meterRegistryProvider = meterRegistryProvider;
    }

    public void recordChecklist(String action, String outcome) {
        increment("devflow.board.checklist.mutations", action, outcome);
    }

    public void recordChecklistAfterCommit(String action, String outcome) {
        registerAfterCommit("devflow.board.checklist.mutations", action, outcome);
    }

    public void recordWatcher(String action, String outcome) {
        increment("devflow.board.watchers.mutations", action, outcome);
    }

    public void recordWatcherAfterCommit(String action, String outcome) {
        registerAfterCommit("devflow.board.watchers.mutations", action, outcome);
    }

    private void registerAfterCommit(String metricName, String action, String outcome) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            increment(metricName, action, outcome);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                increment(metricName, action, outcome);
            }
        });
    }

    private void increment(String metricName, String action, String outcome) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry == null) {
            return;
        }
        try {
            registry.counter(metricName, "action", action, "outcome", outcome).increment();
        } catch (RuntimeException exception) {
            log.warn("Board metric failed name={} action={} exceptionType={}",
                    metricName, action, exception.getClass().getSimpleName());
        }
    }
}
