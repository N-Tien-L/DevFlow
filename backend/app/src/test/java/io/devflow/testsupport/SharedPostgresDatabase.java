package io.devflow.testsupport;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * A fresh database per test class on either of the two common PostgreSQL 17 fixtures.
 * Testcontainers cleans up the servers at the end of the test JVM. Spring closes each
 * class's context and pool while its database is still available.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public abstract class SharedPostgresDatabase {

    protected static Database newPostgresDatabase() {
        return createDatabase(DefaultCluster.POSTGRES);
    }

    protected static Database newDevflowDatabase() {
        return createDatabase(DevflowCluster.POSTGRES);
    }

    private static PostgreSQLContainer<?> startPostgres(String username, String password) {
        PostgreSQLContainer<?> container = new PostgreSQLContainer<>("postgres:17-alpine")
                .withUsername(username)
                .withPassword(password)
                .withStartupTimeout(Duration.ofMinutes(2));
        container.start();
        return container;
    }

    private static Database createDatabase(PostgreSQLContainer<?> container) {
        String name = "test_" + UUID.randomUUID().toString().replace("-", "");
        String adminUrl = container.getJdbcUrl();
        String jdbcUrl = adminUrl.replaceFirst("/" + container.getDatabaseName() + "(?=\\?|$)", "/" + name);
        if (jdbcUrl.equals(adminUrl)) {
            throw new IllegalStateException("Could not select isolated PostgreSQL test database " + name);
        }
        try (var connection = DriverManager.getConnection(adminUrl, container.getUsername(), container.getPassword());
                var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + name + " TEMPLATE template0");
        } catch (SQLException exception) {
            throw new IllegalStateException("Could not create isolated PostgreSQL test database " + name, exception);
        }
        return new Database(container, jdbcUrl);
    }

    // Lazy holders start the server only when a class needs that credential pair.
    private static final class DefaultCluster {
        private static final PostgreSQLContainer<?> POSTGRES = startPostgres("test", "test");
    }

    private static final class DevflowCluster {
        private static final PostgreSQLContainer<?> POSTGRES = startPostgres("devflow", "devflow");
    }

    protected static final class Database {
        private final PostgreSQLContainer<?> container;
        private final String jdbcUrl;

        private Database(PostgreSQLContainer<?> container, String jdbcUrl) {
            this.container = container;
            this.jdbcUrl = jdbcUrl;
        }

        public String getJdbcUrl() {
            return jdbcUrl;
        }

        public String getUsername() {
            return container.getUsername();
        }

        public String getPassword() {
            return container.getPassword();
        }

        public String getDriverClassName() {
            return container.getDriverClassName();
        }
    }
}
