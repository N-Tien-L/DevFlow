package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.split.ai.AiTaskSummaries;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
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

    @Test
    void aSummaryThatIsBeingMadeIsNotStoredAfterTheTaskOrWorkspaceIsGone() {
        var store = AiTaskSummaries.store(jdbc::getDataSource);
        UUID removed = UUID.randomUUID();
        UUID kept = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID first = store.claim(workspace, removed, "vi", "a").orElseThrow();
        UUID second = store.claim(workspace, kept, "vi", "a").orElseThrow();
        UUID third = store.claim(otherWorkspace, other, "vi", "a").orElseThrow();

        jdbc.update("INSERT INTO split_removed_tasks (task_id, workspace_id, removed_at) VALUES (?, ?, now())",
                removed, workspace);
        assertThat(store.save(workspace, removed, "vi", first, "a", "{}")).isFalse();
        assertThatThrownBy(() -> store.claim(workspace, removed, "vi", "a")).isInstanceOf(AiApiException.class);
        assertThat(store.save(workspace, kept, "vi", second, "a", "{}")).isTrue();

        UUID renewed = store.claim(workspace, kept, "vi", "b").orElseThrow();
        eraseCompletely(ErasureCalls.Subject.WORKSPACE, workspace);
        assertThat(store.save(workspace, kept, "vi", renewed, "b", "{}")).isFalse();
        assertThatThrownBy(() -> store.claim(workspace, kept, "en", "b")).isInstanceOf(AiApiException.class);
        assertThat(store.save(otherWorkspace, other, "vi", third, "a", "{}")).isTrue();
        assertThat(jdbc.queryForList("SELECT task_id FROM ai_task_summaries", UUID.class)).containsExactly(other);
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
