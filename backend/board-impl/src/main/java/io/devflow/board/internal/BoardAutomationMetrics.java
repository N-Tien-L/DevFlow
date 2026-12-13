package io.devflow.board.internal;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Low-cardinality Micrometer counters for T-075 board automation rules, task templates, and
 * recurring task scheduler runs.
 */
@Component
public class BoardAutomationMetrics {

    private static final Logger log = LoggerFactory.getLogger(BoardAutomationMetrics.class);

    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    public BoardAutomationMetrics(ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.meterRegistryProvider = meterRegistryProvider;
    }

    public void recordAutomationExecution(String trigger, String action, String outcome) {
        increment("devflow.board.automation.executions",
                "trigger", normalizeTag(trigger),
                "action", normalizeTag(action),
                "outcome", normalizeTag(outcome));
    }

    public void recordAutomationExecutionAfterCommit(String trigger, String action, String outcome) {
        runAfterCommit(() -> recordAutomationExecution(trigger, action, outcome));
    }

    public void recordTemplateInstantiation(String kind, String outcome) {
        increment("devflow.board.templates.instantiations",
                "kind", normalizeTag(kind),
                "outcome", normalizeTag(outcome));
    }

    public void recordTemplateInstantiationAfterCommit(String kind, String outcome) {
        runAfterCommit(() -> recordTemplateInstantiation(kind, outcome));
    }

    public void recordRecurringRun(String outcome) {
        increment("devflow.board.recurring.runs",
                "outcome", normalizeTag(outcome));
    }

    public void recordRecurringRunAfterCommit(String outcome) {
        runAfterCommit(() -> recordRecurringRun(outcome));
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

    private void increment(String name, String... tags) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry == null) {
            return;
        }
        try {
            registry.counter(name, tags).increment();
        } catch (RuntimeException exception) {
            log.warn("Board automation metric failed name={} exceptionType={}",
                    name, exception.getClass().getSimpleName());
        }
    }

    private static String normalizeTag(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        return value.toLowerCase(Locale.ROOT);
    }
}
