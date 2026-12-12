package io.devflow.board.internal;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** Low-cardinality counters for label catalog and assignment operations (T-053). */
@Component
public class BoardLabelMetrics {

    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    public BoardLabelMetrics(ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.meterRegistryProvider = meterRegistryProvider;
    }

    public void record(String operation, String outcome) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry == null) {
            return;
        }
        try {
            registry.counter("devflow.board.labels.operations", "operation", operation, "outcome", outcome)
                    .increment();
        } catch (RuntimeException ignored) {
            // Metrics must never fail a label request.
        }
    }
}