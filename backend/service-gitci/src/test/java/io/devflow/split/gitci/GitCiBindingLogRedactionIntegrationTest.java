package io.devflow.split.gitci;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class GitCiBindingLogRedactionIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");
    private static final byte[] ENCRYPTION_KEY = new byte[32];
    private static final String CURRENT_SECRET = "unlabelled-current-canary";
    private static final String PREVIOUS_SECRET = "unlabelled-previous-canary";

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_gitci");
    private static DriverManagerDataSource dataSource;
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void migrate() {
        POSTGRES.start();
        dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        String migrations = "filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath();
        Flyway.configure().dataSource(dataSource).locations(migrations).schemas("history").defaultSchema("public")
                .load().migrate();
    }

    @AfterAll
    static void stopPostgres() {
        POSTGRES.close();
    }

    @Test
    void redactsCurrentAndRotatedBindingSecretsInPersistedExcerpt() throws Exception {
        UUID failureId = seedLogJob("42", ENCRYPTION_KEY);
        var worker = new GitCiLogFetchAndOutboxWorker(dataSource, (repo, remote, run, attempt, sha) -> """
                Fetch output included %s
                The previous value was unlabelled-previous-
                \tcanary
                ##[error] compilation failed
                """.formatted(CURRENT_SECRET), ENCRYPTION_KEY);

        assertTrue(worker.runOne(NOW));

        String excerpt = jdbc.queryForObject("SELECT raw_log_snippet FROM ci_failures WHERE id = ?",
                String.class, failureId);
        assertFalse(excerpt.contains(CURRENT_SECRET));
        assertFalse(excerpt.contains("unlabelled-previous-"));
        assertTrue(excerpt.contains("compilation failed"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM ci_failure_event_outbox WHERE failure_id = ?",
                Integer.class, failureId));
    }

    @Test
    void takesCleanEvidenceFromAWholeLocalFileOnlyWhenTurnedOn() throws Exception {
        String log = "src/auth/TokenService.java:42: error: bad " + CURRENT_SECRET + "\n" + "working\n".repeat(4_000)
                + "src/Late.java:7: error: password=hunter2hunter2\n";
        UUID off = seedLogJob("51", ENCRYPTION_KEY);
        assertTrue(new GitCiLogFetchAndOutboxWorker(dataSource, (repo, remote, run, attempt, sha) -> log, ENCRYPTION_KEY)
                .runOne(NOW));
        UUID on = seedLogJob("52", ENCRYPTION_KEY);
        var outcomes = new java.util.ArrayList<String>();
        assertTrue(new GitCiLogFetchAndOutboxWorker(dataSource, (repo, remote, run, attempt, sha) -> log, ENCRYPTION_KEY,
                outcomes::add).runOne(NOW));

        String select = "SELECT evidence FROM ci_failures WHERE id = ?";
        assertNull(jdbc.queryForObject(select, String.class, off));
        String evidence = jdbc.queryForObject(select, String.class, on);
        assertTrue(evidence.contains("\"file\":\"src/auth/TokenService.java\",\"line\":42"), evidence);
        assertTrue(evidence.contains("src/Late.java"), "read beyond the stored excerpt");
        assertFalse(evidence.contains(CURRENT_SECRET) || evidence.contains("hunter2"));
        assertEquals(java.util.List.of("stored"), outcomes);
    }

    @Test
    void cleansTheEvidenceThatComesWithAGitHubLogAgain() throws Exception {
        UUID failure = seedLogJob("53", ENCRYPTION_KEY);
        var extractor = new io.devflow.gitci.internal.CiEvidenceExtractor(System.nanoTime() + 5_000_000_000L);
        extractor.read("build", "ATest > a() FAILED\n    X " + CURRENT_SECRET + " at PasswordService.java:12\n");
        var source = new GitCiLogFetchAndOutboxWorker.GitCiLogFetcher() {
            @Override
            public String fetchRawLog(UUID repo, String remote, String run, int attempt, String sha) {
                throw new AssertionError();
            }

            @Override
            public io.devflow.gitci.internal.GitHubActionsLogs.Log fetch(
                    io.devflow.gitci.internal.GitHubActionsLogs.Run run, java.util.List<String> secrets,
                    java.util.function.BooleanSupplier live) {
                return new io.devflow.gitci.internal.GitHubActionsLogs.Log("Error: cut", extractor.result());
            }
        };

        assertTrue(new GitCiLogFetchAndOutboxWorker(dataSource, source, ENCRYPTION_KEY, outcome -> { }).runOne(NOW));

        String evidence = jdbc.queryForObject("SELECT evidence FROM ci_failures WHERE id = ?", String.class, failure);
        assertTrue(evidence.contains("PasswordService.java:12"), evidence);
        assertFalse(evidence.contains(CURRENT_SECRET));
    }

    @Test
    void keepsExcerptAndOutboxEmptyWhenBindingSecretCannotBeDecrypted() throws Exception {
        byte[] mismatchedKey = ENCRYPTION_KEY.clone();
        mismatchedKey[0] = 1;
        UUID failureId = seedLogJob("43", mismatchedKey);
        var worker = new GitCiLogFetchAndOutboxWorker(dataSource,
                (repo, remote, run, attempt, sha) -> fail("Provider should not be called without redaction material"),
                ENCRYPTION_KEY);

        assertTrue(worker.runOne(NOW));

        assertEquals("REDACTION_UNAVAILABLE", jdbc.queryForObject(
                "SELECT log_error_code FROM ci_failures WHERE id = ?", String.class, failureId));
        assertNull(jdbc.queryForObject("SELECT raw_log_snippet FROM ci_failures WHERE id = ?", String.class, failureId));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM ci_failure_event_outbox WHERE failure_id = ?",
                Integer.class, failureId));
    }

    private static UUID seedLogJob(String providerRepositoryId, byte[] previousEncryptionKey) throws Exception {
        var request = new FixtureRunRequest(
                FixtureEnvironment.STAGING_ISOLATED, "staging.local", Set.of("staging.local"), "v1",
                FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "test-operator", null);
        UUID repositoryId = new GitCiOfflineBindingCommand(dataSource).execute(
                request, UUID.randomUUID(), UUID.randomUUID(), providerRepositoryId, "devflow/example-" + providerRepositoryId,
                "https://github.com/devflow/example-" + providerRepositoryId, CURRENT_SECRET, ENCRYPTION_KEY).repositoryId();
        String previousEnvelope = GitCiOfflineBindingCommand.encryptCanonicalEnvelope(
                repositoryId, PREVIOUS_SECRET, previousEncryptionKey);
        jdbc.update("""
                UPDATE repositories SET previous_webhook_secret_ciphertext = ?, previous_secret_valid_until = ? WHERE id = ?
                """, previousEnvelope, Timestamp.from(NOW.minusSeconds(3600)), repositoryId);
        UUID pipelineId = jdbc.queryForObject("""
                INSERT INTO ci_pipelines (repository_id, pipeline_id, commit_sha, status)
                VALUES (?, '1', ?, 'FAILED') RETURNING id
                """, UUID.class, repositoryId, "d".repeat(40));
        UUID failureId = jdbc.queryForObject("""
                INSERT INTO ci_failures (pipeline_id, failure_key, stage_name, job_name, log_status)
                VALUES (?, 'example', 'build', 'test', 'PENDING') RETURNING id
                """, UUID.class, pipelineId);
        jdbc.update("INSERT INTO ci_log_fetch_jobs (pipeline_id, failure_id, next_attempt_at) VALUES (?, ?, ?)",
                pipelineId, failureId, Timestamp.from(NOW));
        return failureId;
    }
}
