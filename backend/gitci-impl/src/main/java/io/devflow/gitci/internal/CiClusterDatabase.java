package io.devflow.gitci.internal;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@DependsOnDatabaseInitialization
final class CiClusterDatabase {
    private static final Logger log = LoggerFactory.getLogger(CiClusterDatabase.class);
    private final JdbcTemplate jdbc;
    private boolean postgres;
    private boolean vector;

    CiClusterDatabase(JdbcTemplate jdbc, MeterRegistry metrics) {
        this.jdbc = jdbc;
        metrics.gauge("devflow.gitci.ci.cluster.vector.available", this, db -> db.vector ? 1 : 0);
    }

    @PostConstruct
    void detect() {
        postgres = Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>)
                connection -> "PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())));
        if (!postgres) return;
        vector = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT (
                    SELECT COUNT(*) FROM pg_attribute a
                    JOIN pg_type t ON t.oid=a.atttypid
                    JOIN pg_extension e ON e.extnamespace=t.typnamespace AND e.extname='vector'
                    WHERE NOT a.attisdropped AND t.typname='vector' AND a.atttypmod=1536
                        AND pg_type_is_visible(t.oid)
                        AND ((a.attrelid=to_regclass('ci_failures') AND a.attname='embedding')
                          OR (a.attrelid=to_regclass('ci_failure_clusters') AND a.attname IN ('centroid','centroid_sum')))
                ) = 3
                """, Boolean.class));
        if (!vector) log.warn("CI failure clustering is using normalized hashes because vector storage is unavailable");
    }

    boolean postgres() { return postgres; }
    boolean vector() { return vector; }
}
