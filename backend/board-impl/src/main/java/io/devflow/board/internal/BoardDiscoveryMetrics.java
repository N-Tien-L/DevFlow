package io.devflow.board.internal;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Low-cardinality telemetry for the discovery read endpoints (T-055). Never records search text, titles,
 * descriptions or user identities; {@code reason} must come from the bounded set used here.
 */
@Component
public class BoardDiscoveryMetrics {

    static final String SEARCH = "search";
    static final String MY_TASKS = "my-tasks";

    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    public BoardDiscoveryMetrics(ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.meterRegistryProvider = meterRegistryProvider;
    }

    public void record(String endpoint, long rows, long durationNanos) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry == null) {
            return;
        }
        registry.counter("devflow.board.discovery.requests", "endpoint", endpoint).increment();
        if (rows > 0) {
            registry.counter("devflow.board.discovery.rows", "endpoint", endpoint).increment(rows);
        }
        registry.timer("devflow.board.discovery.duration", "endpoint", endpoint)
                .record(durationNanos, TimeUnit.NANOSECONDS);
    }

    public void throttled(String endpoint) {
        increment("devflow.board.discovery.throttled", endpoint, "throttled", "rate_limited");
    }

    public void failed(String endpoint, String reason) {
        increment("devflow.board.discovery.failures", endpoint, "failure", reason);
    }

    private void increment(String name, String endpoint, String tag, String value) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry != null) {
            registry.counter(name, "endpoint", endpoint, tag, value).increment();
        }
    }
}
