package io.devflow.split;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class GitCiErasureTest extends ErasureContract {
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
        return "gitci";
    }

    @Override
    JdbcTemplate jdbc() {
        return jdbc;
    }

    @Override
    Map<ErasureCalls.Subject, ErasureCalls.Eraser> erasers() {
        return GitCiRuntime.erasers(jdbc.getDataSource());
    }

    @Override
    Map<String, String> values() {
        return Map.ofEntries(
                Map.entry("repositories.webhook_secret_ref", "'reference'"),
                Map.entry("repositories.remote_repo_id", ":random"),
                Map.entry("git_commits.sha", "md5(random()::text) || '00000000'"),
                Map.entry("ci_pipelines.commit_sha", "md5(random()::text) || '00000000'"),
                Map.entry("ci_failure_event_outbox.commit_sha", "md5(random()::text) || '00000000'"),
                Map.entry("ci_failure_event_outbox.provider_run_id", "'1'"),
                Map.entry("ci_failure_event_outbox.claim_token", "null"),
                Map.entry("ci_log_fetch_jobs.claim_token", "null"),
                Map.entry("git_domain_event_outbox.id", "md5(:workspace)::uuid"),
                Map.entry("git_domain_event_outbox.event_type", "'git.commit_linked'"),
                Map.entry("git_domain_event_outbox.claim_token", "null"),
                Map.entry("split_transport_deliveries.event_id", "md5(:workspace)::uuid"),
                Map.entry("ci_failures.normalized_hash", "md5(random()::text) || md5(random()::text)"),
                Map.entry("ci_failures.match_method", "'SEED'"),
                Map.entry("ci_failures.assigned_at", "now()"),
                Map.entry("github_webhook_receipts.payload_sha256", "md5(random()::text) || md5(random()::text)"));
    }

    @Override
    Set<String> notPeople() {
        return Set.of("event_id", "aggregate_id", "correlation_id", "causation_id");
    }

    @Override
    String lateEvent() {
        return "task.references_removed";
    }

    @Override
    Set<String> alsoOfWorkspace() {
        return Set.of("split_transport_deliveries");
    }
}
