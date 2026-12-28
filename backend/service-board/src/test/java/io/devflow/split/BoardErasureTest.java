package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class BoardErasureTest extends ErasureContract {
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");
    @TempDir static Path temp;
    private static JdbcTemplate jdbc;
    private static BoardErasure erasure;
    private static ConfigurableApplicationContext board;

    @BeforeAll
    static void migrate() throws Exception {
        POSTGRES.start();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()));
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        jdbc.execute("CREATE EXTENSION pg_trgm");
        Database.configureFlyway(jdbc.getDataSource(), "classpath:db/migration").migrate();
        jdbc.execute("""
                CREATE FUNCTION another_task(space text) RETURNS uuid LANGUAGE sql AS $$
                    INSERT INTO tasks SELECT (jsonb_populate_record(t, jsonb_build_object('id', gen_random_uuid(),
                        'task_number', t.task_number + 1))).* FROM tasks t WHERE t.key_workspace_id = space::uuid
                    RETURNING id $$
                """);
        erasure = new BoardErasure(jdbc.getDataSource());
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", "board", "server.port", 0, "management.server.port", 0,
                "spring.main.banner-mode", "off"));
        app.addInitializers(context -> {
            var beans = context.getBeanFactory();
            beans.registerSingleton("ready", (BooleanSupplier) () -> true);
            beans.registerSingleton("onShutdown", (Runnable) () -> {});
            beans.registerSingleton("splitMeters", new SimpleMeterRegistry());
            BoardApplication.registerRest(jdbc.getDataSource(), beans);
            beans.registerSingleton("boardErasure", erasure);
        });
        board = app.run("--devflow.split.auth-url=http://127.0.0.1:9", "--devflow.board.recurring.enabled=false",
                "--devflow.split.internal-secret-file=" + Files.write(temp.resolve("split.key"), new byte[32]));
    }

    @AfterAll
    static void stop() {
        if (board != null) board.close();
        POSTGRES.stop();
    }

    @Override
    String owner() {
        return "board";
    }

    @Override
    JdbcTemplate jdbc() {
        return jdbc;
    }

    @Override
    Map<ErasureCalls.Subject, ErasureCalls.Eraser> erasers() {
        return BoardApplication.erasers(erasure);
    }

    @Override
    Map<String, String> values() {
        return Map.ofEntries(
                Map.entry("tasks.is_archived", "true"),
                Map.entry("tasks.archived_at", "now()"),
                Map.entry("board_audit_events.cause", "'MANUAL'"),
                Map.entry("board_audit_events.source_event_id", "null"),
                Map.entry("board_audit_events.comment_id", "null"),
                Map.entry("board_audit_events.source_column_id", "null"),
                Map.entry("board_audit_events.destination_column_id", "null"),
                Map.entry("task_links.blocked_task_id", "another_task(:workspace)"),
                Map.entry("board_automation_rules.trigger_config_json", "json_build_object('assigneeId', :user)::text"),
                Map.entry("task_custom_field_values.text_value", "'text'"),
                Map.entry("task_comment_mentions.end_offset", "1"),
                Map.entry("task_comment_mentions.start_offset", "0"),
                Map.entry("board_custom_fields.field_type", "'TEXT'"),
                Map.entry("board_recurring_tasks.cadence", "'DAILY'"),
                // Keeps the attachment worker, which runs in this test, away from the seeded rows.
                Map.entry("attachment_deletion_outbox.next_attempt_at", "now() + interval '1 day'"),
                Map.entry("task_tags.color", "'#123456'"),
                Map.entry("board_account_cleanup_jobs.kind", "'WORKSPACE'"),
                Map.entry("board_account_cleanup_jobs.subject_id", ":workspace"),
                Map.entry("board_account_cleanup_jobs.lock_user_id", ":random"));
    }

    @Override
    Set<String> notPeople() {
        return Set.of("event_id", "aggregate_id", "correlation_id", "causation_id", "resource_id",
                "idempotency_key", "repository_id");
    }

    @Override
    String lateEvent() {
        return "git.pr_merged";
    }

    @Override
    Set<String> alsoOfWorkspace() {
        return Set.of("board_account_cleanup_jobs");
    }

    /** Stands for the attachment worker: the files of the workspace are queued, and storage confirms them later. */
    @Override
    void finishBackgroundWork(UUID erased) {
        assertThat(jdbc.update("DELETE FROM attachment_deletion_outbox WHERE workspace_id = ?", erased))
                .as("the queued file of the seed and those of the attachment").isEqualTo(3);
    }
}
