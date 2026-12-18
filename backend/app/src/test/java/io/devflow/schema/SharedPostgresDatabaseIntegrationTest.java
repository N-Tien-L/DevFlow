package io.devflow.schema;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.testsupport.SharedPostgresDatabase;
import java.net.URI;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;

class SharedPostgresDatabaseIntegrationTest extends SharedPostgresDatabase {

    private static final Database FIRST = newPostgresDatabase();
    private static final Database SECOND = newPostgresDatabase();

    @Test
    void reusesTheServerAndKeepsTablesInTheirOwnDatabase() throws Exception {
        assertThat(URI.create(FIRST.getJdbcUrl().substring("jdbc:".length())).getAuthority())
                .isEqualTo(URI.create(SECOND.getJdbcUrl().substring("jdbc:".length())).getAuthority());

        try (var first = DriverManager.getConnection(FIRST.getJdbcUrl(), FIRST.getUsername(), FIRST.getPassword());
                var second = DriverManager.getConnection(SECOND.getJdbcUrl(), SECOND.getUsername(), SECOND.getPassword());
                var firstStatement = first.createStatement();
                var secondStatement = second.createStatement()) {
            firstStatement.execute("CREATE TABLE public.isolation_probe (id int PRIMARY KEY)");
            try (var result = secondStatement.executeQuery("SELECT to_regclass('public.isolation_probe')")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString(1)).isNull();
            }
        }
    }

    @Test
    void permitsBothDatabasesToHoldTheSameAdvisoryLockAtOnce() throws Exception {
        try (var first = DriverManager.getConnection(FIRST.getJdbcUrl(), FIRST.getUsername(), FIRST.getPassword());
                var second = DriverManager.getConnection(SECOND.getJdbcUrl(), SECOND.getUsername(), SECOND.getPassword());
                var firstStatement = first.createStatement();
                var secondStatement = second.createStatement();
                var firstLock = firstStatement.executeQuery("SELECT pg_try_advisory_lock(42117)");
                var secondLock = secondStatement.executeQuery("SELECT pg_try_advisory_lock(42117)")) {
            assertThat(firstLock.next()).isTrue();
            assertThat(firstLock.getBoolean(1)).isTrue();
            assertThat(secondLock.next()).isTrue();
            assertThat(secondLock.getBoolean(1)).isTrue();
        }
    }
}
