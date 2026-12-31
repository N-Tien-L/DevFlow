package io.devflow.split.gitci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class SplitGitHubWebhookConsistencyIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant BASE_TIME = Instant.parse("2026-12-26T11:00:00Z");
    private static final String SECRET = "whsec_gitci_consistency_test_12345";
    private static final String PAUSED_DELIVERY = "paused-delivery";
    private static final String OVERLAPPING_DELIVERY = "overlapping-delivery";
    private static final long RECEIPT_LOCK = 8501L;
    private static final AtomicLong REMOTE_REPO_IDS = new AtomicLong(77_000);
    private static final int PR_NUMBER = 42;
    private static final long WORKFLOW_ID = 5001;
    private static final String OLD_SHA = "a".repeat(40);
    private static final String NEW_SHA = "b".repeat(40);
    private static final String PR_URL = "https://github.com/devflow/consistency/pull/42";

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("devflow_gitci");

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void migrateDatabase() {
        POSTGRES.start();
        dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        String migrations = "filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath();
        Flyway.configure().dataSource(dataSource).locations(migrations).schemas("history").defaultSchema("public")
                .load().migrate();

        // Pause the first transaction after it has made its visibility-dependent decision.
        jdbc.execute("""
                CREATE FUNCTION pause_webhook_receipt() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    PERFORM pg_advisory_xact_lock(8501);
                    RETURN NEW;
                END $$;
                CREATE TRIGGER pause_webhook_receipt BEFORE UPDATE ON github_webhook_receipts
                FOR EACH ROW
                WHEN (NEW.delivery_id = 'paused-delivery' AND NEW.status = 'COMPLETED')
                EXECUTE FUNCTION pause_webhook_receipt()
                """);
    }

    @AfterAll
    static void stopDatabase() {
        POSTGRES.stop();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void overlappingPushAndFailedWorkflowPersistOneFailureLinkAndIntent(boolean workflowFirst) throws Exception {
        try (var fixture = new Fixture()) {
            assertOverlapPersistsFailure(fixture, fixture.push(NEW_SHA), workflowFirst);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void overlappingPullRequestAndFailedWorkflowPersistOneFailureLinkAndIntent(boolean workflowFirst) throws Exception {
        try (var fixture = new Fixture()) {
            assertOverlapPersistsFailure(fixture, fixture.pullRequest(
                    "opened", "open", false, "T-001 Open", "feature/current", "main", PR_URL, NEW_SHA, BASE_TIME),
                    workflowFirst);
        }
    }

    @Test
    void storesTheWorkflowOfARunAndAcceptsARunWithoutOne() throws Exception {
        try (var fixture = new Fixture()) {
            assertAccepted(fixture.send(UUID.randomUUID().toString(), fixture.workflow(NEW_SHA)));
            assertThat(jdbc.queryForObject("SELECT workflow_id FROM ci_pipelines WHERE repository_id=?", Long.class,
                    fixture.repositoryId)).isEqualTo(4242L);
        }
        try (var fixture = new Fixture()) {
            assertAccepted(fixture.send(UUID.randomUUID().toString(), new Delivery("workflow_run", Map.of(
                    "action", "completed", "repository", Map.of("id", fixture.remoteId),
                    "workflow_run", Map.of("id", 99, "run_attempt", 1, "head_sha", NEW_SHA, "head_branch", "main",
                            "conclusion", "success", "updated_at", BASE_TIME.toString())))));
            assertThat(jdbc.queryForObject("SELECT workflow_id FROM ci_pipelines WHERE repository_id=?", Long.class,
                    fixture.repositoryId)).isNull();
        }
    }

    @Test
    void updatedPullRequestHeadFindsFailedWorkflowForExistingTaskLink() throws Exception {
        try (var fixture = new Fixture()) {
            assertAccepted(fixture.send("opened", fixture.pullRequest(
                    "opened", "open", false, "T-001 Open", "feature/current", "main", PR_URL, OLD_SHA, BASE_TIME)));
            assertAccepted(fixture.send("failed-new-head", fixture.workflow(NEW_SHA)));
            assertAccepted(fixture.send("synchronize", fixture.pullRequest(
                    "synchronize", "open", false, "Updated title", "feature/current", "main", PR_URL,
                    NEW_SHA, BASE_TIME.plusSeconds(10))));
            assertFailureLinked(fixture, 3);
        }
    }

    @Test
    void repositoryLockTimeoutLeavesDeliveryAvailableForRedelivery() throws Exception {
        try (var fixture = new Fixture(); var hold = dataSource.getConnection()) {
            hold.setAutoCommit(false);
            try (var statement = hold.prepareStatement("SELECT id FROM repositories WHERE id = ? FOR NO KEY UPDATE")) {
                statement.setObject(1, fixture.repositoryId);
                statement.execute();
            }
            Delivery push = fixture.push(NEW_SHA);
            try {
                assertEquals(503, fixture.send("retryable", push).get(15, TimeUnit.SECONDS).statusCode());
                assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM github_webhook_receipts WHERE repository_id = ?",
                        Integer.class, fixture.repositoryId));
            } finally {
                hold.rollback();
            }
            assertAccepted(fixture.send("retryable", push));
            assertEquals(1, completedReceipts(fixture.repositoryId));
        }
    }

    @Test
    void stalePullRequestKeepsMetadataHeadLinksAndOutbox() throws Exception {
        try (var fixture = new Fixture()) {
            Instant mergedAt = BASE_TIME.plusSeconds(30);
            assertAccepted(fixture.send("failed-old-head", fixture.workflow(OLD_SHA)));
            assertAccepted(fixture.send("merged", fixture.pullRequest(
                    "closed", "closed", true, "T-001 Merged", "feature/current", "main", PR_URL, NEW_SHA, mergedAt)));
            var storedPr = jdbc.queryForMap("SELECT * FROM pull_requests WHERE repository_id = ?", fixture.repositoryId);
            var storedEvents = jdbc.queryForList(
                    "SELECT * FROM git_domain_event_outbox WHERE repository_id = ?", fixture.repositoryId);

            // The terminal guard must also reject a non-merged payload with a newer provider timestamp.
            assertAccepted(fixture.send("late-open", fixture.pullRequest(
                    "opened", "open", false, "T-002 Stale", "feature/old", "develop", PR_URL + "?old", OLD_SHA,
                    mergedAt.plusSeconds(5))));
            // An older merged payload must also be ignored, even though its status matches the stored PR.
            assertAccepted(fixture.send("old-merge", fixture.pullRequest(
                    "closed", "closed", true, "T-002 Old merge", "feature/old", "develop", PR_URL + "?old", OLD_SHA,
                    mergedAt.minusSeconds(5))));

            assertAll(
                    () -> assertEquals(storedPr, jdbc.queryForMap(
                            "SELECT * FROM pull_requests WHERE repository_id = ?", fixture.repositoryId)),
                    () -> assertEquals(List.of(fixture.firstTaskId), jdbc.queryForList("""
                            SELECT l.task_id FROM git_pull_request_task_links l
                            JOIN pull_requests pr ON pr.id = l.pull_request_id WHERE pr.repository_id = ?
                            """, UUID.class, fixture.repositoryId)),
                    () -> assertEquals(storedEvents, jdbc.queryForList(
                            "SELECT * FROM git_domain_event_outbox WHERE repository_id = ?", fixture.repositoryId)),
                    () -> assertEquals(0, jdbc.queryForObject(
                            "SELECT count(*) FROM split_ci_task_failed_intents WHERE repository_id = ?",
                            Integer.class, fixture.repositoryId)),
                    () -> assertEquals(4, completedReceipts(fixture.repositoryId)));
        }
    }

    @Test
    void unversionedPullRequestUpdatesLeaveKnownProviderStateUntouched() throws Exception {
        try (var fixture = new Fixture()) {
            Instant providerVersion = BASE_TIME.minusSeconds(20);
            assertAccepted(fixture.send("opened", fixture.pullRequest(
                    "opened", "open", false, "T-001 Open", "feature/current", "main", PR_URL, NEW_SHA, providerVersion)));
            assertAccepted(fixture.send("failed-old-head", fixture.workflow(OLD_SHA)));
            var storedPr = jdbc.queryForMap("SELECT * FROM pull_requests WHERE repository_id = ?", fixture.repositoryId);

            assertAccepted(fixture.send("missing-version", fixture.pullRequestWithVersion(
                    "edited", "open", false, "T-002 Missing version", "feature/old", "develop", PR_URL, OLD_SHA, null)));
            assertAccepted(fixture.send("invalid-version", fixture.pullRequestWithVersion(
                    "synchronize", "open", false, "T-002 Invalid version", "feature/old", "develop", PR_URL, OLD_SHA, "bad")));

            assertAll(
                    () -> assertEquals(storedPr, jdbc.queryForMap(
                            "SELECT * FROM pull_requests WHERE repository_id = ?", fixture.repositoryId)),
                    () -> assertEquals(0, jdbc.queryForObject(
                            "SELECT count(*) FROM split_ci_task_failed_intents WHERE repository_id = ?",
                            Integer.class, fixture.repositoryId)),
                    () -> assertEquals(4, completedReceipts(fixture.repositoryId)));
        }
    }

    @Test
    void firstUnversionedPullRequestAllowsLaterVersionedDelivery() throws Exception {
        try (var fixture = new Fixture()) {
            assertAccepted(fixture.send("unversioned-open", fixture.pullRequestWithVersion(
                    "opened", "open", false, "T-001 Open", "feature/current", "main", PR_URL, OLD_SHA, null)));
            assertNull(jdbc.queryForMap(
                    "SELECT provider_updated_at FROM pull_requests WHERE repository_id = ?", fixture.repositoryId)
                    .get("provider_updated_at"));

            assertAccepted(fixture.send("versioned-synchronize", fixture.pullRequest(
                    "synchronize", "open", false, "T-001 Updated", "feature/current", "main", PR_URL, NEW_SHA,
                    BASE_TIME.minusSeconds(20))));

            assertEquals(NEW_SHA, jdbc.queryForObject(
                    "SELECT head_sha FROM pull_requests WHERE repository_id = ?", String.class, fixture.repositoryId));
            assertEquals(2, completedReceipts(fixture.repositoryId));
        }
    }

    private static void assertOverlapPersistsFailure(Fixture fixture, Delivery taskLink, boolean workflowFirst)
            throws Exception {
        Delivery workflow = fixture.workflow(NEW_SHA);
        Delivery first = workflowFirst ? workflow : taskLink;
        Delivery second = workflowFirst ? taskLink : workflow;
        CompletableFuture<HttpResponse<Void>> firstResponse;
        CompletableFuture<HttpResponse<Void>> secondResponse;
        try (var hold = dataSource.getConnection()) {
            hold.setAutoCommit(false);
            try (var statement = hold.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
                statement.setLong(1, RECEIPT_LOCK);
                statement.execute();
            }

            firstResponse = fixture.send(PAUSED_DELIVERY, first);
            try {
                await(() -> triggerWaiterPid().isPresent() || firstResponse.isDone());
                int firstPid = triggerWaiterPid().orElseThrow(() -> new AssertionError(
                        "First webhook completed without waiting at its receipt update"));
                secondResponse = fixture.send(OVERLAPPING_DELIVERY, second);
                // Release the trigger only after the second request has reached the work in question.
                await(() -> secondResponse.isDone() || Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT EXISTS (
                            SELECT 1 FROM pg_locks WHERE NOT granted AND ? = ANY(pg_blocking_pids(pid))
                        )
                        """, Boolean.class, firstPid)));
            } finally {
                hold.rollback();
            }
        }

        assertAccepted(firstResponse);
        assertAccepted(secondResponse);
        assertFailureLinked(fixture, 2);
    }

    private static void assertFailureLinked(Fixture fixture, int receiptCount) {
        UUID pipelineId = jdbc.queryForObject("""
                SELECT id FROM ci_pipelines
                WHERE repository_id = ? AND commit_sha = ? AND status = 'FAILED'
                """, UUID.class, fixture.repositoryId, NEW_SHA);
        UUID eventId = CiTaskFailedEvent.idFor(pipelineId, fixture.firstTaskId);
        assertAll(
                () -> assertEquals(receiptCount, completedReceipts(fixture.repositoryId)),
                () -> assertEquals(List.of(fixture.firstTaskId), jdbc.queryForList(
                        "SELECT task_id FROM ci_failed_task_links WHERE pipeline_id = ?", UUID.class, pipelineId)),
                () -> assertEquals(List.of(eventId), jdbc.queryForList(
                        "SELECT event_id FROM split_ci_task_failed_intents WHERE pipeline_id = ?", UUID.class, pipelineId)),
                () -> assertEquals(List.of("notification"), jdbc.queryForList(
                        "SELECT destination FROM split_transport_deliveries WHERE event_id = ?",
                        String.class, eventId)));
    }

    private static Optional<Integer> triggerWaiterPid() {
        return jdbc.queryForList("""
                SELECT pid FROM pg_locks
                WHERE locktype = 'advisory' AND classid = 0 AND objid = ? AND objsubid = 1 AND NOT granted
                """, Integer.class, RECEIPT_LOCK).stream().findFirst();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) {
                fail("Timed out waiting for concurrent webhook transaction");
            }
            Thread.sleep(20);
        }
    }

    private static int completedReceipts(UUID repositoryId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM github_webhook_receipts WHERE repository_id = ? AND status = 'COMPLETED'
                """, Integer.class, repositoryId);
    }

    private static void assertAccepted(CompletableFuture<HttpResponse<Void>> response) throws Exception {
        assertEquals(204, response.get(15, TimeUnit.SECONDS).statusCode());
    }

    private record Delivery(String event, Map<String, Object> body) {
    }

    private static final class Fixture implements AutoCloseable {

        private final long remoteId = REMOTE_REPO_IDS.incrementAndGet();
        private final UUID workspaceId = UUID.randomUUID();
        private final UUID boardId = UUID.randomUUID();
        private final UUID firstTaskId = UUID.randomUUID();
        private final UUID secondTaskId = UUID.randomUUID();
        private final UUID repositoryId;
        private final HttpClient client = HttpClient.newHttpClient();
        private final SplitGitHubWebhookHttpServer server;

        private Fixture() throws Exception {
            byte[] secretKey = new byte[32];
            var request = new FixtureRunRequest(
                    FixtureEnvironment.STAGING_ISOLATED, "staging.local", Set.of("staging.local"),
                    "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "ops-test", null);
            repositoryId = new GitCiOfflineBindingCommand(dataSource).execute(
                    request, workspaceId, boardId, Long.toString(remoteId), "devflow/consistency",
                    "https://github.com/devflow/consistency", SECRET, secretKey).repositoryId();
            var verifier = new GitHubRawWebhookVerifier(dataSource, secretKey);
            GitCiScopedReadGateway scopedReads = new GitCiScopedReadGateway() {

                @Override
                public Optional<UUID> findUserIdByGitHubId(long githubId) {
                    return Optional.empty();
                }

                @Override
                public boolean isWorkspaceMember(UUID workspace, UUID user) {
                    return false;
                }

                @Override
                public boolean boardBelongsToWorkspace(UUID workspace, UUID board) {
                    return workspaceId.equals(workspace) && boardId.equals(board);
                }

                @Override
                public Map<String, ResolvedTaskRef> resolveTaskReferences(
                        UUID workspace, UUID board, List<String> keys) {
                    if (!boardBelongsToWorkspace(workspace, board)) {
                        return Map.of();
                    }
                    if (keys.contains("T-001")) {
                        return Map.of("T-001", new ResolvedTaskRef(firstTaskId, board, workspace, "T-001", false));
                    }
                    if (keys.contains("T-002")) {
                        return Map.of("T-002", new ResolvedTaskRef(secondTaskId, board, workspace, "T-002", false));
                    }
                    return Map.of();
                }

                @Override
                public Optional<Boolean> checkTaskInWorkspace(UUID workspace, UUID task) {
                    return Optional.of(workspaceId.equals(workspace) && (firstTaskId.equals(task) || secondTaskId.equals(task)));
                }
            };
            var service = new SplitGitHubWebhookService(dataSource, verifier, scopedReads);
            server = new SplitGitHubWebhookHttpServer(service, Clock.fixed(BASE_TIME, ZoneOffset.UTC));
        }

        private Delivery workflow(String sha) {
            return new Delivery("workflow_run", Map.of(
                    "action", "completed",
                    "repository", Map.of("id", remoteId),
                    "workflow_run", Map.of(
                            "id", WORKFLOW_ID, "run_attempt", 1, "head_sha", sha,
                            "head_branch", "main", "conclusion", "failure", "updated_at", BASE_TIME.toString(),
                            "workflow_id", 4242)));
        }

        private Delivery push(String sha) {
            return new Delivery("push", Map.of(
                    "repository", Map.of("id", remoteId),
                    "ref", "refs/heads/feature/current",
                    "commits", List.of(Map.of("id", sha, "message", "T-001 linked", "timestamp", BASE_TIME.toString()))));
        }

        private Delivery pullRequest(
                String action, String state, boolean merged, String title, String branch, String base, String url,
                String sha, Instant updatedAt) {
            return pullRequestWithVersion(action, state, merged, title, branch, base, url, sha, updatedAt.toString());
        }

        private Delivery pullRequestWithVersion(
                String action, String state, boolean merged, String title, String branch, String base, String url,
                String sha, String providerVersion) {
            var pr = new LinkedHashMap<String, Object>(Map.of(
                    "number", PR_NUMBER, "title", title, "state", state, "merged", merged,
                    "html_url", url, "head", Map.of("ref", branch, "sha", sha), "base", Map.of("ref", base)));
            if (providerVersion != null) {
                pr.put("updated_at", providerVersion);
            }
            return new Delivery("pull_request", Map.of(
                    "action", action,
                    "repository", Map.of("id", remoteId),
                    "pull_request", pr));
        }

        private CompletableFuture<HttpResponse<Void>> send(String deliveryId, Delivery delivery) throws Exception {
            byte[] bytes = JSON.writeValueAsBytes(delivery.body());
            var request = HttpRequest.newBuilder(URI.create(server.webhookUrl(repositoryId)))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .header("X-GitHub-Event", delivery.event())
                    .header("X-GitHub-Delivery", deliveryId)
                    .header("X-Hub-Signature-256", GitHubRawWebhookVerifier.signHmacSha256(bytes, SECRET))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
                    .build();
            return client.sendAsync(request, HttpResponse.BodyHandlers.discarding());
        }

        @Override
        public void close() {
            server.close();
            client.close();
        }
    }
}
