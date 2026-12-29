package io.devflow.gitci.internal;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/** Hash-only deployments are healthy. Expose the capability on the management port. */
@Component
final class CiClusteringHealthIndicator implements HealthIndicator {
    private final CiClusterDatabase database;
    private final CiFailureClusterWorker worker;

    CiClusteringHealthIndicator(CiClusterDatabase database, CiFailureClusterWorker worker) {
        this.database = database;
        this.worker = worker;
    }

    @Override
    public Health health() {
        String mode = !worker.enabled() ? "disabled" : database.vector() ? "vector" : "hash";
        return Health.up().withDetail("mode", mode).build();
    }
}
