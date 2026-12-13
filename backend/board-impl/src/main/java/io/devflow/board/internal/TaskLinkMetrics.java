package io.devflow.board.internal;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** Low-cardinality Micrometer counters for task dependency link mutations (T-066). */
@Component
public class TaskLinkMetrics {

    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    public TaskLinkMetrics(ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.meterRegistryProvider = meterRegistryProvider;
    }

    public void record(String action, String outcome) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry == null) {
            return;
        }
        try {
            registry.counter("devflow.board.task_links", "action", action, "outcome", outcome).increment();
        } catch (RuntimeException ignored) {
            // Metrics must never fail a dependency link request.
        }
    }
}
