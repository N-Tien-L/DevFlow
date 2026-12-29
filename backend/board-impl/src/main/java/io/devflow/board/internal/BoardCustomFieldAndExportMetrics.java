package io.devflow.board.internal;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Low-cardinality Micrometer counters and timers for Board custom fields and exports (T-076). */
@Component
public class BoardCustomFieldAndExportMetrics {

    private static final Logger log = LoggerFactory.getLogger(BoardCustomFieldAndExportMetrics.class);

    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    public BoardCustomFieldAndExportMetrics(ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.meterRegistryProvider = meterRegistryProvider;
    }

    public void recordCustomField(String action, String outcome) {
        incrementCustomField(action, outcome);
    }

    public void recordCustomFieldAfterCommit(String action, String outcome) {
        runAfterCommit(() -> incrementCustomField(action, outcome));
    }

    public void recordExport(String format, String outcome, long durationNanos) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry == null) {
            return;
        }
        try {
            registry.counter("devflow.board.exports",
                    "format", format, "outcome", outcome).increment();
            Timer.builder("devflow.board.exports.duration")
                    .tag("format", format)
                    .register(registry)
                    .record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
        } catch (RuntimeException exception) {
            log.warn("Board export metric failed format={} exceptionType={}",
                    format, exception.getClass().getSimpleName());
        }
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

    private void incrementCustomField(String action, String outcome) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry == null) {
            return;
        }
        try {
            registry.counter("devflow.board.custom_fields",
                    "action", action, "outcome", outcome).increment();
        } catch (RuntimeException exception) {
            log.warn("Custom field metric failed action={} exceptionType={}",
                    action, exception.getClass().getSimpleName());
        }
    }
}
