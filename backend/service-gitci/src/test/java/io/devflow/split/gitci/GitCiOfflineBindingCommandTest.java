package io.devflow.split.gitci;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * T-085 D4 Task 6.4: Offline owner command verification for GitCI binding (V52+V57),
 * proving webhook ingestion stays OFF, secret is encrypted, reruns are idempotent,
 * client suppression flags / production targets are refused, and zero imported data,
 * outbox rows, or broker deliveries are produced.
 */
class GitCiOfflineBindingCommandTest {

    @Test
    void givenFreshGitCiDatabase_whenRunningOfflineBindingTwice_thenStableIdZeroSideEffectsAndWebhookOffUntilVerified()
            throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:17-alpine")
                .withUsername("postgres").withDatabaseName("devflow_gitci")) {
            pg.start();
            var ds = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            try (Connection c = ds.getConnection(); var st = c.createStatement()) {
                st.execute("CREATE SCHEMA history");
                st.execute("CREATE EXTENSION pgcrypto");
            }
            String gitciMig = "filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath();
            Flyway.configure().dataSource(ds).locations(gitciMig).schemas("history").defaultSchema("public").load().migrate();

            var cmd = new GitCiOfflineBindingCommand(ds);
            byte[] key = new byte[32];
            java.util.Arrays.fill(key, (byte) 7);
            UUID workspaceId = UUID.randomUUID();
            UUID boardId = UUID.randomUUID();
            String secret = "whsec_super_secret_demo_value";

            // Reject production and client suppression flag
            var prodReq = new FixtureRunRequest(
                    FixtureEnvironment.PRODUCTION, "prod.devflow.io", Set.of("prod.devflow.io"),
                    "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "ops-tien", null);
            assertThrows(IllegalStateException.class, () -> cmd.execute(
                    prodReq, workspaceId, boardId, "998877", "demo/repo", "https://github.com/demo/repo", secret, key));

            var suppressedReq = new FixtureRunRequest(
                    FixtureEnvironment.STAGING_ISOLATED, "staging.local", Set.of("staging.local"),
                    "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, true, "ops-tien", null);
            assertThrows(IllegalStateException.class, () -> cmd.execute(
                    suppressedReq, workspaceId, boardId, "998877", "demo/repo", "https://github.com/demo/repo", secret, key));

            // Valid offline CLI run TWICE
            var validReq = new FixtureRunRequest(
                    FixtureEnvironment.STAGING_ISOLATED, "staging.local", Set.of("staging.local"),
                    "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "ops-tien", null);
            var first = cmd.execute(
                    validReq, workspaceId, boardId, "998877", "demo/repo", "https://github.com/demo/repo", secret, key);
            var second = cmd.execute(
                    validReq, workspaceId, boardId, "998877", "demo/repo", "https://github.com/demo/repo", secret, key);

            assertEquals(first.repositoryId(), second.repositoryId(), "Rerun must preserve stable repository UUID");
            assertFalse(first.signedIngestionEnabled(), "Webhook ingestion must stay OFF during fixture prep");
            assertFalse(cmd.isSignedIngestionEnabled());

            // Verify secret encrypted (plaintext absent) and ZERO imported data or outbox rows
            assertEquals(1L, count(ds, "repositories"));
            assertEquals(0L, count(ds, "git_commits"));
            assertEquals(0L, count(ds, "pull_requests"));
            assertEquals(0L, count(ds, "ci_pipelines"));
            assertEquals(0L, count(ds, "git_domain_event_outbox"));
            assertEquals(0L, count(ds, "ci_failure_event_outbox"));
            assertEquals(0L, count(ds, "split_transport_deliveries"));

            try (Connection c = ds.getConnection();
                    PreparedStatement ps = c.prepareStatement("SELECT webhook_secret_ciphertext FROM repositories");
                    ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                String cipher = rs.getString(1);
                assertTrue(cipher.startsWith("v1:1:"));
                assertFalse(cipher.contains(secret), "Plaintext webhook secret must never be stored");
                assertEquals(secret, GitCiOfflineBindingCommand.decryptCanonicalEnvelope(first.repositoryId(), cipher, key));
                assertThrows(IllegalStateException.class, () ->
                        GitCiOfflineBindingCommand.decryptCanonicalEnvelope(UUID.randomUUID(), cipher, key));
            }

            // Ownership drift on rerun must fail closed
            assertThrows(IllegalStateException.class, () -> cmd.execute(
                    validReq, UUID.randomUUID(), boardId, "998877", "demo/repo",
                    "https://github.com/demo/repo", secret, key));

            assertThrows(IllegalStateException.class, () -> cmd.execute(
                    validReq, workspaceId, boardId, "998877", "demo/repo",
                    "https://github.com/demo/repo", "different-webhook-secret", key));
            assertThrows(IllegalStateException.class, () -> cmd.execute(
                    validReq, workspaceId, boardId, "998877", "demo/repo",
                    "https://github.com/demo/repo", secret, new byte[32]));

            // Enable signed ingestion ONLY after zero-side-effect verification passes
            assertThrows(IllegalStateException.class, () -> cmd.enableSignedIngestionAfterVerification(false));
            cmd.enableSignedIngestionAfterVerification(true);
            assertTrue(cmd.isSignedIngestionEnabled());
        }
    }

    private static long count(DataSource ds, String table) throws Exception {
        try (Connection c = ds.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM " + table);
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
