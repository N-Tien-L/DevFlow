package io.devflow.split;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class NotificationErasureTest extends ErasureContract {
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void migrate() {
        POSTGRES.start();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()));
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        Database.configureFlyway(jdbc.getDataSource(), "classpath:db/migration").migrate();
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @Override
    String owner() {
        return "notification";
    }

    @Override
    JdbcTemplate jdbc() {
        return jdbc;
    }

    @Override
    Map<ErasureCalls.Subject, ErasureCalls.Eraser> erasers() {
        return NotificationApplication.erasers(jdbc.getDataSource());
    }

    @Override
    Map<String, String> values() {
        return Map.ofEntries(
                Map.entry("deadline_risk_pending.severity", "'LOW'"),
                Map.entry("notification_email_outbox.mode", "'DAILY'"));
    }

    @Override
    Set<String> notPeople() {
        return Set.of("event_id", "aggregate_id", "correlation_id", "causation_id", "claim_token",
                "task_id", "board_id", "target_id", "pipeline_id", "ci_pipeline_id", "reference_id", "resource_id");
    }

    @Override
    String lateEvent() {
        return "task.assigned";
    }
}
