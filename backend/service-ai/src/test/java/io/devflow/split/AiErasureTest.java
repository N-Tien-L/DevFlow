package io.devflow.split;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class AiErasureTest extends ErasureContract {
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
        return "ai";
    }

    @Override
    JdbcTemplate jdbc() {
        return jdbc;
    }

    @Override
    Map<ErasureCalls.Subject, ErasureCalls.Eraser> erasers() {
        return AiApplication.erasers(jdbc.getDataSource());
    }

    @Override
    Map<String, String> values() {
        return Map.ofEntries(
                Map.entry("ai_deadline_risk_flags.severity", "'LOW'"),
                Map.entry("ai_task_summaries.claim_id", "null"),
                Map.entry("ai_answer_outcomes.feature", "'suggested_fix'"),
                Map.entry("ai_answer_outcomes.outcome", "'SHOWN'"),
                Map.entry("ai_answer_outcomes.reported_at", "NULL"));
    }

    @Override
    Set<String> notPeople() {
        return Set.of("event_id", "aggregate_id", "correlation_id", "causation_id");
    }

    @Override
    String lateEvent() {
        return "task.references_removed";
    }
}
