package io.devflow.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.*;

class ComparisonDatabaseTest {
    @Test
    void rejectsSplitTargetsBeforeBootstrap() {
        for (String key : ComparisonDatabase.URLS) {
            for (String url : new String[]{"jdbc:postgresql://db/devflow_board?sslmode=require",
                    "jdbc:postgresql:devflow%5Fauth", "jdbc:postgresql://db/devflow?PGDBNAME=devflow_ai"}) {
                var env = new MockEnvironment().withProperty(key, url);
                assertThrows(IllegalStateException.class, () -> new ComparisonDatabase().initializeEnvironment(env));
            }
        }
        new ComparisonDatabase().initializeEnvironment(new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:postgresql://localhost/devflow"));
    }
    @Test
    void checksRelaxedPropertiesAndRoles() {
        rejects("spring.datasource.hikari.jdbcUrl", "jdbc:postgresql://db/devflow%5Fauth/");
        rejects("spring.datasource.hikari.dataSourceProperties.PGDATABASE", "devflow_gitci");
        rejects("spring.datasource.hikari.data-source-properties.PGDBNAME", "devflow_board");
        rejects("spring.datasource.hikari.dataSourceProperties.user", "ai_migration");
        rejects("spring.datasource.username", "notification_runtime");
        rejects("spring.flyway.user", "board_migration");
        rejects("PGDATABASE", "devflow_board");
        rejects("spring.datasource.url", "jdbc:postgresql://db/devflow?user=board_runtime");
        var env = new MockEnvironment();
        env.getPropertySources().addFirst(new org.springframework.core.env.SystemEnvironmentPropertySource(
                "systemEnvironment", java.util.Map.of("SPRING_DATASOURCE_HIKARI_JDBCURL", "jdbc:postgresql://db/devflow_ai")));
        assertThrows(IllegalStateException.class, () -> new ComparisonDatabase().initializeEnvironment(env));
        new ComparisonDatabase().initializeEnvironment(new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:postgresql://localhost/devflow?password=50%"));
    }

    private void rejects(String key, String value) {
        assertThrows(IllegalStateException.class, () -> new ComparisonDatabase().initializeEnvironment(
                new MockEnvironment().withProperty(key, value)), key);
    }

    @Test
    void registeredAtBootstrap() {
        assertTrue(org.springframework.core.io.support.SpringFactoriesLoader.forDefaultResourceLocation()
                .load(org.springframework.context.ApplicationContextInitializer.class)
                .stream().anyMatch(ComparisonDatabase.class::isInstance));
    }
}
