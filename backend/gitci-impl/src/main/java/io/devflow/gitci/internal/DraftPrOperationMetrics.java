package io.devflow.gitci.internal;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
final class DraftPrOperationMetrics {
    private final JdbcTemplate jdbc;

    DraftPrOperationMetrics(JdbcTemplate jdbc, MeterRegistry metrics) {
        this.jdbc = jdbc;
        metrics.gauge("devflow.gitci.draft.operation.oldest.stuck.seconds",
                this, DraftPrOperationMetrics::oldestStuckSeconds);
    }

    private double oldestStuckSeconds() {
        try {
            // A lease can expire between writes. An unleased pending or ambiguous dispatch also needs observation.
            return jdbc.queryForObject("""
                    SELECT GREATEST(COALESCE(EXTRACT(EPOCH FROM CURRENT_TIMESTAMP - MIN(created_at)), 0), 0)
                    FROM github_draft_operations
                    WHERE terminal_at IS NULL AND stage <> 'SUCCEEDED'
                      AND (lease_until <= CURRENT_TIMESTAMP OR (lease_until IS NULL AND
                           stage IN ('TREE_PENDING', 'COMMIT_PENDING', 'REF_PENDING', 'PR_PENDING',
                                     'RECONCILIATION_REQUIRED')))
                    """, Double.class);
        } catch (DataAccessException unavailable) {
            return Double.NaN;
        }
    }
}
