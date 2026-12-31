package io.devflow.split.ai;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.ai.internal.taskhelp.TaskSummaryStore;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** The claim of a shared summary on PostgreSQL. */
class AiTaskSummariesTest {
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");
    private static JdbcTemplate jdbc;
    private static TaskSummaryStore store;

    private final UUID workspace = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();

    @BeforeAll
    static void migrate() {
        POSTGRES.start();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()));
        jdbc.execute("CREATE SCHEMA history");
        Flyway.configure().dataSource(jdbc.getDataSource()).defaultSchema("public").schemas("history")
                .locations("filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath()).load().migrate();
        store = AiTaskSummaries.store(jdbc::getDataSource);
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @Test
    void oneOfTwoCallersGetsTheClaim() throws Exception {
        var together = new CyclicBarrier(2);
        Callable<Optional<UUID>> claim = () -> {
            together.await();
            return store.claim(workspace, task, "vi", "a");
        };
        try (var callers = Executors.newFixedThreadPool(2)) {
            int won = 0;
            for (var result : callers.invokeAll(List.of(claim, claim))) {
                if (result.get().isPresent()) won++;
            }
            assertThat(won).isEqualTo(1);
        }
        assertThat(store.find(workspace, task, "vi")).contains(new TaskSummaryStore.Row(null, null, null, true));
        assertThat(store.claim(workspace, task, "en", "a")).as("each language has its own text").isPresent();
        assertThat(store.find(UUID.randomUUID(), task, "vi")).isEmpty();
    }

    @Test
    void aStoredTextIsReplacedOnlyByOneOfOtherInput() {
        UUID claim = store.claim(workspace, task, "vi", "a").orElseThrow();
        assertThat(store.save(workspace, task, "vi", claim, "a", "one")).isTrue();

        assertThat(store.claim(workspace, task, "vi", "a")).isEmpty();
        UUID next = store.claim(workspace, task, "vi", "b").orElseThrow();
        var older = store.find(workspace, task, "vi").orElseThrow();
        assertThat(older.content()).isEqualTo("one");
        assertThat(older.claimed()).isTrue();
        assertThat(older.createdAt()).isNotNull();

        store.release(task, "vi", next);
        assertThat(store.find(workspace, task, "vi").orElseThrow().claimed()).isFalse();
        assertThat(store.claim(workspace, task, "vi", "b")).isPresent();
    }

    @Test
    void anExpiredClaimIsTakenOverAndItsOwnerCanNoLongerStoreOrRelease() {
        UUID crashed = store.claim(workspace, task, "vi", "a").orElseThrow();
        assertThat(jdbc.queryForObject("SELECT claimed_until - now() BETWEEN interval '110 seconds' "
                + "AND interval '121 seconds' FROM ai_task_summaries WHERE task_id = ?", Boolean.class, task)).isTrue();
        jdbc.update("UPDATE ai_task_summaries SET claimed_until = now() - interval '1 second' WHERE task_id = ?", task);
        assertThat(store.find(workspace, task, "vi").orElseThrow().claimed()).isFalse();

        UUID next = store.claim(workspace, task, "vi", "a").orElseThrow();

        assertThat(store.save(workspace, task, "vi", crashed, "a", "late")).isFalse();
        store.release(task, "vi", crashed);
        assertThat(store.find(workspace, task, "vi").orElseThrow().claimed()).isTrue();
        assertThat(store.save(workspace, task, "vi", next, "a", "text")).isTrue();
    }
}
