package io.devflow.board.internal;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** Low-cardinality Micrometer metrics for task attachments and outbox object cleanup (T-067). */
@Component
public class TaskAttachmentMetrics {

    private final ObjectProvider<MeterRegistry> meterRegistryProvider;
    private final AtomicLong pendingCleanup = new AtomicLong();
    private final AtomicBoolean gaugeRegistered = new AtomicBoolean(false);

    public TaskAttachmentMetrics(ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.meterRegistryProvider = meterRegistryProvider;
    }

    public void recordAttachment(String action, String outcome) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry != null) {
            registry.counter("devflow.board.attachments", "action", action, "outcome", outcome).increment();
        }
    }

    public void recordCleanup(String result) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry != null) {
            registry.counter("devflow.board.attachment_cleanup", "result", result).increment();
        }
    }

    public void updatePendingCleanup(long count) {
        pendingCleanup.set(Math.max(0L, count));
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry != null && gaugeRegistered.compareAndSet(false, true)) {
            Gauge.builder("devflow.board.attachment_cleanup.pending", pendingCleanup, AtomicLong::get)
                    .description("Task attachment object-storage deletion outbox rows pending completion")
                    .register(registry);
        }
    }
}
