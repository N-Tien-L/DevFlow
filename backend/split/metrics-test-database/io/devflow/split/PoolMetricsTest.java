package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The pool that a running service opens reports its own figures. */
class PoolMetricsTest {

    @TempDir
    Path temp;

    @Test
    void runtimePoolIsScraped() throws Exception {
        var config = new HikariConfig();
        // Nothing answers here. The pool figures exist without a database.
        config.setJdbcUrl("jdbc:postgresql://127.0.0.1:1/devflow_" + MetricsStack.OWNER);
        config.setInitializationFailTimeout(-1);
        config.setMinimumIdle(0);
        config.setMaximumPoolSize(3);
        config.setPoolName(MetricsStack.OWNER);
        var configured = new AtomicReference<DataSource>();
        try (var data = new HikariDataSource(config);
                var stack = new MetricsStack(temp, Database.runtime(data, (pool, beans) -> configured.set(pool)))) {
            assertThat(configured.get()).isSameAs(data);
            String label = "{pool=\"" + MetricsStack.OWNER + "\"}";
            assertThat(stack.scrape()).contains("hikaricp_connections_max" + label + " 3.0",
                    "hikaricp_connections_active" + label, "hikaricp_connections_pending" + label,
                    "hikaricp_connections_timeout_total" + label);
        }
    }
}
