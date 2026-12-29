package io.devflow.split.gitci;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** Which webhooks report activity. Those with a Git event for Board do not, because Board sends that hint. */
class SplitGitHubWebhookActivityTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant BASE = Instant.parse("2026-12-26T11:00:00Z");
    private static final String SECRET = "whsec_gitci_activity_test_12345";
    private static final String SHA = "a".repeat(40);
    private static final String NEXT_SHA = "b".repeat(40);
    private static final AtomicLong REMOTE_IDS = new AtomicLong(88_000);
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("devflow_gitci");
    private static JdbcTemplate jdbc;

    private record Activity(UUID workspace, Set<UUID> tasks) {}

    private final List<Activity> activity = new ArrayList<>();
    private final long remoteId = REMOTE_IDS.incrementAndGet();
    private final UUID workspace = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final UUID first = UUID.randomUUID();
    private final UUID second = UUID.randomUUID();
    private UUID repository;
    private SplitGitHubWebhookService service;
    private int deliveries;
    private boolean authDown;

    @BeforeAll
    static void migrate() {
        POSTGRES.start();
        var data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        Flyway.configure().dataSource(data)
                .locations("filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath())
                .schemas("history").defaultSchema("public").load().migrate();
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @BeforeEach
    void bind() throws Exception {
        byte[] key = new byte[32];
        repository = new GitCiOfflineBindingCommand(jdbc.getDataSource()).execute(
                new FixtureRunRequest(FixtureEnvironment.STAGING_ISOLATED, "staging.local", Set.of("staging.local"),
                        "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "ops-test", null),
                workspace, board, Long.toString(remoteId), "devflow/activity", "https://github.com/devflow/activity",
                SECRET, key).repositoryId();
        service = new SplitGitHubWebhookService(jdbc.getDataSource(),
                new GitHubRawWebhookVerifier(jdbc.getDataSource(), key), new References(),
                (changedWorkspace, tasks) -> activity.add(new Activity(changedWorkspace, tasks)));
    }

    @Test
    void openedAndMergedPullRequestsLeaveTheHintToBoard() throws Exception {
        accept("pull_request", pullRequest("opened", "open", false, "T-001 Work", SHA, 0));
        accept("pull_request", pullRequest("closed", "closed", true, "T-001 Work", SHA, 10));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM git_domain_event_outbox WHERE repository_id=?",
                Integer.class, repository)).isEqualTo(2);
        assertThat(activity).isEmpty();
    }

    @Test
    void otherPullRequestUpdatesReportEveryLinkedTaskOnce() throws Exception {
        accept("pull_request", pullRequest("opened", "open", false, "T-001 Work", SHA, 0));
        var edited = pullRequest("edited", "open", false, "T-002 Renamed", SHA, 10);
        accept("pull_request", edited);
        assertThat(activity).containsExactly(new Activity(workspace, Set.of(first, second)));

        // The same delivery again, and an older state under a new delivery.
        assertThat(send("delivery-" + deliveries, "pull_request", edited).duplicateDelivery()).isTrue();
        accept("pull_request", pullRequest("synchronize", "open", false, "T-001 Work", NEXT_SHA, 5));
        assertThat(activity).hasSize(1);
        accept("pull_request", pullRequest("closed", "closed", false, "T-002 Renamed", SHA, 20));
        assertThat(activity).hasSize(2);
    }

    @Test
    void aMergeReportsOnlyTheLinkedTasksWithoutAGitEvent() throws Exception {
        accept("pull_request", pullRequest("opened", "open", false, "T-001 Work", SHA, 0));
        accept("pull_request", pullRequest("closed", "closed", true, "T-002 Renamed", SHA, 10));
        assertThat(activity).containsExactly(new Activity(workspace, Set.of(first)));
    }

    @Test
    void everyNewWorkflowResultOfALinkedCommitIsReportedOnce() throws Exception {
        accept("push", Map.of("repository", Map.of("id", remoteId), "ref", "refs/heads/main", "commits",
                List.of(Map.of("id", SHA, "message", "T-001 linked", "timestamp", BASE.toString()))));
        assertThat(activity).as("Board sends the hint of a linked commit").isEmpty();
        int run = 0;
        for (String conclusion : List.of("success", "failure", "cancelled")) {
            accept("workflow_run", workflow(++run, conclusion, SHA));
            assertThat(activity).hasSize(run).last().isEqualTo(new Activity(workspace, Set.of(first)));
        }
        var repeated = new LinkedHashMap<>(workflow(run, "cancelled", SHA));
        repeated.put("sender", Map.of("id", 7));
        accept("workflow_run", repeated);
        accept("workflow_run", workflow(++run, "success", NEXT_SHA));
        assertThat(activity).as("a repeated result and an unlinked commit").hasSize(3);
    }

    @Test
    void refusedOrRolledBackWebhooksReportNothing() throws Exception {
        accept("pull_request", pullRequest("opened", "open", false, "T-001 Work", SHA, 0));
        byte[] body = JSON.writeValueAsBytes(pullRequest("edited", "open", false, "T-001 Edited", SHA, 10));
        assertThat(service.handleWebhook(repository, "pull_request", "forged", "sha256=" + "0".repeat(64),
                "application/json", body, BASE).httpStatus()).isEqualTo(401);
        accept("workflow_run", workflow(1, "success", SHA));
        activity.clear();
        assertThat(send("conflict", "workflow_run", workflow(1, "failure", SHA)).httpStatus()).isEqualTo(409);
        assertThat(activity).isEmpty();
    }

    @Test
    void aFailingListenerDoesNotFailTheWebhook() throws Exception {
        byte[] key = new byte[32];
        service = new SplitGitHubWebhookService(jdbc.getDataSource(),
                new GitHubRawWebhookVerifier(jdbc.getDataSource(), key), new References(), (changed, tasks) -> {
                    throw new IllegalStateException("closed");
                });
        accept("pull_request", pullRequest("opened", "open", false, "T-001 Work", SHA, 0));
        accept("pull_request", pullRequest("edited", "open", false, "T-001 Edited", SHA, 10));
    }

    @Test
    void anAuthOutageDuringTheActorLookupStillAcceptsThePullRequest() throws Exception {
        authDown = true;
        var merged = new LinkedHashMap<>(pullRequest("closed", "closed", true, "T-001 Work", SHA, 0));
        merged.put("sender", Map.of("id", 7));
        accept("pull_request", merged);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM git_domain_event_outbox WHERE repository_id=?",
                Integer.class, repository)).isEqualTo(1);
    }

    private void accept(String event, Map<String, Object> body) throws Exception {
        var outcome = send("delivery-" + ++deliveries, event, body);
        assertThat(outcome.httpStatus()).as(outcome.problemCode()).isEqualTo(204);
        assertThat(outcome.duplicateDelivery()).isFalse();
    }

    private SplitGitHubWebhookService.WebhookOutcome send(String delivery, String event, Map<String, Object> body)
            throws Exception {
        byte[] bytes = JSON.writeValueAsBytes(body);
        return service.handleWebhook(repository, event, delivery, GitHubRawWebhookVerifier.signHmacSha256(bytes, SECRET),
                "application/json", bytes, BASE.plusSeconds(60));
    }

    private Map<String, Object> pullRequest(String action, String state, boolean merged, String title, String sha,
            int second) {
        var pr = new LinkedHashMap<String, Object>(Map.of("number", 42, "title", title, "state", state,
                "merged", merged, "html_url", "https://github.com/devflow/activity/pull/42",
                "head", Map.of("ref", "feature/current", "sha", sha), "base", Map.of("ref", "main"),
                "updated_at", BASE.plusSeconds(second).toString()));
        return Map.of("action", action, "repository", Map.of("id", remoteId), "pull_request", pr);
    }

    private Map<String, Object> workflow(int run, String conclusion, String sha) {
        return Map.of("action", "completed", "repository", Map.of("id", remoteId), "workflow_run", Map.of(
                "id", 5000 + run, "run_attempt", 1, "head_sha", sha, "head_branch", "main",
                "conclusion", conclusion, "updated_at", BASE.toString()));
    }

    private final class References implements GitCiScopedReadGateway {
        @Override
        public Optional<UUID> findUserIdByGitHubId(long githubId) {
            if (authDown) throw new IllegalStateException("Owner read unavailable");
            return Optional.empty();
        }

        @Override
        public boolean isWorkspaceMember(UUID workspaceId, UUID user) {
            return false;
        }

        @Override
        public boolean boardBelongsToWorkspace(UUID workspaceId, UUID boardId) {
            return true;
        }

        @Override
        public Map<String, ResolvedTaskRef> resolveTaskReferences(UUID workspaceId, UUID boardId, List<String> keys) {
            var found = new LinkedHashMap<String, ResolvedTaskRef>();
            for (String key : keys) {
                found.put(key, new ResolvedTaskRef("T-001".equals(key) ? first : second, boardId, workspaceId, key, false));
            }
            return found;
        }

        @Override
        public Optional<Boolean> checkTaskInWorkspace(UUID workspaceId, UUID task) {
            return Optional.of(true);
        }
    }
}
