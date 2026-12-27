package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.devflow.gitci.internal.SplitGitHubChecksStub;
import io.devflow.split.contract.auth.AuthDecisionRequest;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.AuthDecisionStatus;
import io.devflow.split.contract.auth.InternalAuthDecisionService;
import io.devflow.split.contract.transport.BrokerPublishStatus;
import io.devflow.split.gitci.GitCiLogFetchAndOutboxWorker;
import io.devflow.split.gitci.GitCiOfflineBindingCommand;
import io.devflow.split.gitci.GitCiOutboxRelayWorker;
import io.devflow.split.gitci.GitCiScopedReadGateway;
import io.devflow.split.gitci.GitHubRawWebhookVerifier;
import io.devflow.split.gitci.SplitGitHubWebhookService;
import io.devflow.split.transport.RabbitMqSplitBroker;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class GitCiSplitHttpIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_gitci");
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID FOREIGN_WORKSPACE = UUID.randomUUID();
    private static final UUID BOARD = UUID.randomUUID();
    private static final UUID ARCHIVED_TASK = UUID.randomUUID();
    private static final UUID LINKED_REPO = UUID.randomUUID();
    private static final UUID PR = UUID.randomUUID();
    private static final UUID OWNER_USER = UUID.randomUUID();
    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID MEMBER = UUID.randomUUID();
    private static final UUID FOREIGN_USER = UUID.randomUUID();
    private static final String API = "/api/v1/gitci/workspaces/";
    private static final String WORKSPACE_API = API + WORKSPACE;
    private static final String REPOSITORIES = WORKSPACE_API + "/repositories";
    private static final String CALLBACK_ORIGIN = "https://devflow.test";
    private static final byte[] INTERNAL_KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
    private static final byte[] REPOSITORY_KEY = new byte[32];
    private static final AtomicBoolean AUTH_FAILED = new AtomicBoolean();
    private static final AtomicBoolean SESSION_REVOKED = new AtomicBoolean();
    /** Roles that Auth changed after the seed; an empty value is a removed member. */
    private static final Map<UUID, Optional<String>> CHANGED_ROLES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final AtomicInteger GITHUB_CALLS = new AtomicInteger();

    @TempDir static Path temp;
    private static JdbcTemplate jdbc;
    private static DriverManagerDataSource runtime;
    private static HttpServer boardReads;
    private static ServletWebServerApplicationContext auth;
    private static ServletWebServerApplicationContext owner;
    private static ServletWebServerApplicationContext gateway;

    @BeforeAll
    static void startStack() throws Exception {
        POSTGRES.start();
        var migration = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(migration);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        Database.configureFlyway(migration, "classpath:db/migration").migrate();
        jdbc.execute("CREATE ROLE gitci_runtime LOGIN PASSWORD 'local-test-only'");
        jdbc.execute("GRANT USAGE ON SCHEMA public TO gitci_runtime");
        jdbc.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO gitci_runtime");
        runtime = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "gitci_runtime", "local-test-only");
        assertThat(Database.ready(runtime, "gitci", "gitci_runtime")).isTrue();
        var random = new SecureRandom();
        random.nextBytes(REPOSITORY_KEY);
        Path keyFile = Files.write(temp.resolve("internal.key"), INTERNAL_KEY);
        Path repositoryKey = Files.writeString(temp.resolve("repository.key"),
                Base64.getEncoder().encodeToString(REPOSITORY_KEY));
        boardReads = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        ScopedReads.registerHandler(boardReads, "board", INTERNAL_KEY, parts -> Boolean.toString(
                WORKSPACE.toString().equals(parts[5]) && switch (parts[4]) {
                    case "board" -> BOARD.toString().equals(parts[6]);
                    case "task-visible" -> ARCHIVED_TASK.toString().equals(parts[6]);
                    default -> false;
                }));
        boardReads.start();
        seedPullRequest();

        String key = "--devflow.split.internal-secret-file=" + keyFile;
        auth = start("auth", Map.of("authDecisions", new Decisions(), "membershipReads", new Memberships()), key);
        String authUrl = "--devflow.split.auth-url=" + base(auth);
        owner = start("gitci", Map.of("signedWebhook", new Object(),
                "testGitHubPullRequestReader", SplitGitHubChecksStub.reader(LINKED_REPO, GITHUB_CALLS)), authUrl, key,
                "--devflow.split.gitci-key-file=" + repositoryKey,
                "--devflow.split.board-reads-url=http://127.0.0.1:" + boardReads.getAddress().getPort(),
                "--GITCI_PUBLIC_BASE_URL=" + CALLBACK_ORIGIN);
        gateway = start("", Map.of(), authUrl, key, "--devflow.split.gitci-url=" + base(owner));
    }

    @AfterAll
    static void stopStack() {
        if (gateway != null) gateway.close();
        if (owner != null) owner.close();
        if (auth != null) auth.close();
        if (boardReads != null) boardReads.stop(0);
        HTTP.close();
        POSTGRES.close();
    }

    @Test
    void ownerTestsAndDisconnectsWithTheMountedKeyAndKeepsPendingDeliveries() throws Exception {
        call(gateway, "POST", REPOSITORIES, MEMBER, register("acme/not-allowed"), 403, "WORKSPACE_ADMIN_REQUIRED");
        call(gateway, "POST", REPOSITORIES, OWNER_USER, "{\"repository\":\"invalid\"}", 400, "VALIDATION_FAILED");
        var response = call(gateway, "POST", REPOSITORIES, OWNER_USER, register("acme/new-repo"), 201, null);
        var registered = JSON.readTree(response.body());
        UUID id = UUID.fromString(registered.path("repository").path("id").asText());
        String path = REPOSITORIES + "/" + id;
        assertThat(response.headers().firstValue("Location")).contains(path);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(registered.path("repository").path("callbackUrl").asText()).startsWith(CALLBACK_ORIGIN + "/api/v1/");
        String secret = registered.path("webhookSecret").asText();
        String ciphertext = jdbc.queryForObject("SELECT webhook_secret_ciphertext FROM repositories WHERE id=?", String.class, id);
        assertThat(!secret.isBlank() && !ciphertext.contains(secret)
                && secret.equals(GitCiOfflineBindingCommand.decryptCanonicalEnvelope(id, ciphertext, REPOSITORY_KEY))).isTrue();

        var listed = call(gateway, "GET", REPOSITORIES, ADMIN, null, 200, null);
        assertThat(JSON.readTree(listed.body()).path("repositories").toString()).contains(id.toString());
        assertThat(listed.body().contains(secret) || listed.body().contains(ciphertext)).isFalse();
        call(gateway, "GET", REPOSITORIES, MEMBER, null, 403, "WORKSPACE_ADMIN_REQUIRED");
        call(gateway, "POST", path + "/test", ADMIN, null, 403, "WORKSPACE_OWNER_REQUIRED");
        call(gateway, "DELETE", path, MEMBER, null, 403, "WORKSPACE_OWNER_REQUIRED");
        int priorCalls = GITHUB_CALLS.get();
        var diagnosis = JSON.readTree(call(gateway, "POST", path + "/test", OWNER_USER, null, 200, null).body());
        assertThat(diagnosis.path("result").asText()).isEqualTo("RECEIVER_DISABLED");
        assertThat(GITHUB_CALLS.get()).isEqualTo(priorCalls);

        UUID pending = addPendingCommitDelivery(id);
        call(gateway, "DELETE", path, OWNER_USER, null, 204, null);
        call(gateway, "POST", path + "/test", OWNER_USER, null, 404, "REPOSITORY_NOT_FOUND");
        assertThat(jdbc.queryForObject("""
                SELECT disconnected_at IS NOT NULL AND webhook_secret_ciphertext IS NULL
                 AND previous_webhook_secret_ciphertext IS NULL AND webhook_secret_key_version IS NULL
                FROM repositories WHERE id=?
                """, Boolean.class, id)).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT disconnected_at IS NULL AND webhook_secret_ciphertext IS NOT NULL
                FROM repositories WHERE id=?
                """, Boolean.class, LINKED_REPO)).isTrue();

        var broker = mock(RabbitMqSplitBroker.class);
        when(broker.publishMandatory(any())).thenReturn(BrokerPublishStatus.CONFIRMED);
        assertThat(new GitCiOutboxRelayWorker(runtime, broker).relayOne(Instant.now())).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM git_domain_event_outbox WHERE id=?",
                String.class, pending)).isEqualTo("PUBLISHED");
        assertThat(jdbc.queryForObject("SELECT status FROM split_transport_deliveries WHERE event_id=?",
                String.class, pending)).isEqualTo("CONFIRMED");
    }

    @Test
    void disconnectFencesAnAlreadyVerifiedPrivateDeliveryBeforeItsFirstWrite() throws Exception {
        var created = JSON.readTree(call(gateway, "POST", REPOSITORIES, OWNER_USER,
                register("acme/disconnect-race"), 201, null).body());
        UUID id = UUID.fromString(created.path("repository").path("id").asText());
        jdbc.update("UPDATE repositories SET remote_repo_id='82' WHERE id=?", id);

        var board = mock(GitCiScopedReadGateway.class);
        when(board.resolveTaskReferences(WORKSPACE, BOARD, List.of("T-001"))).thenAnswer(invocation -> {
            call(gateway, "DELETE", REPOSITORIES + "/" + id, OWNER_USER, null, 204, null);
            return Map.of();
        });
        var webhook = new SplitGitHubWebhookService(runtime, new GitHubRawWebhookVerifier(runtime, REPOSITORY_KEY), board);
        byte[] push = """
                {"repository":{"id":82},"ref":"refs/heads/T-001","commits":[
                  {"id":"0123456789abcdef0123456789abcdef01234567","message":"Example"}]}
                """.getBytes(StandardCharsets.UTF_8);
        var result = webhook.handleWebhook(id, "push", "disconnect-race",
                GitHubRawWebhookVerifier.signHmacSha256(push, created.path("webhookSecret").asText()),
                "application/json", push, Instant.now());

        verify(board).resolveTaskReferences(WORKSPACE, BOARD, List.of("T-001"));
        assertThat(jdbc.queryForObject("SELECT disconnected_at IS NOT NULL FROM repositories WHERE id=?",
                Boolean.class, id)).isTrue();
        assertThat(result.httpStatus()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_webhook_receipts WHERE repository_id=?",
                Long.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM git_commits WHERE repository_id=?",
                Long.class, id)).isZero();

        // The same delivery is accepted while the repository stays connected.
        var connected = mock(GitCiScopedReadGateway.class);
        when(connected.resolveTaskReferences(WORKSPACE, BOARD, List.of("T-001"))).thenReturn(Map.of());
        byte[] accepted = new String(push, StandardCharsets.UTF_8).replace("82", "81").getBytes(StandardCharsets.UTF_8);
        String linkedSecret = GitCiOfflineBindingCommand.decryptCanonicalEnvelope(LINKED_REPO, jdbc.queryForObject(
                "SELECT webhook_secret_ciphertext FROM repositories WHERE id=?", String.class, LINKED_REPO), REPOSITORY_KEY);
        assertThat(new SplitGitHubWebhookService(runtime, new GitHubRawWebhookVerifier(runtime, REPOSITORY_KEY), connected)
                .handleWebhook(LINKED_REPO, "push", "still-connected",
                        GitHubRawWebhookVerifier.signHmacSha256(accepted, linkedSecret), "application/json", accepted,
                        Instant.now()).httpStatus()).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_webhook_receipts WHERE repository_id=?",
                Long.class, LINKED_REPO)).isEqualTo(1);
    }

    @Test
    void disconnectStopsQueuedAndRunningLogJobsEvenAfterReconnect() throws Exception {
        assertDisconnectStopsLogJobs("acme/log-race", false);
        assertDisconnectStopsLogJobs("acme/log-race-failed", true);
    }

    private static void assertDisconnectStopsLogJobs(String name, boolean fetchFails) throws Exception {
        var created = JSON.readTree(call(gateway, "POST", REPOSITORIES, OWNER_USER,
                register(name), 201, null).body());
        UUID id = UUID.fromString(created.path("repository").path("id").asText());
        String oldSecret = created.path("webhookSecret").asText();
        UUID running = addLogJob(id, "7001", Instant.now().minusSeconds(60));
        UUID queued = addLogJob(id, "7002", Instant.now().minusSeconds(30));
        var worker = new GitCiLogFetchAndOutboxWorker(runtime, (repository, remote, run, attempt, sha) -> {
            assertThat(run).isEqualTo("7001");
            call(gateway, "DELETE", REPOSITORIES + "/" + id, OWNER_USER, null, 204, null);
            call(gateway, "POST", REPOSITORIES, OWNER_USER, register(name), 201, null);
            if (fetchFails) throw new IOException("synthetic provider failure");
            return "compilation failed near " + oldSecret;
        }, REPOSITORY_KEY);

        assertThat(worker.runOne(Instant.now())).isTrue();
        assertThat(worker.runOne(Instant.now().plusSeconds(3600))).isFalse();
        assertThat(jdbc.queryForObject("SELECT disconnected_at IS NULL FROM repositories WHERE id=?",
                Boolean.class, id)).as("reconnected under the same ID").isTrue();
        for (UUID failure : List.of(running, queued)) {
            assertThat(jdbc.queryForObject("""
                    SELECT f.log_status || '|' || j.status || '|' || j.error_code || '|' || (f.raw_log_snippet IS NULL)
                    FROM ci_failures f JOIN ci_log_fetch_jobs j ON j.failure_id=f.id WHERE f.id=?
                    """, String.class, failure)).isEqualTo("UNAVAILABLE|FAILED|REPOSITORY_BINDING_CHANGED|true");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ci_failure_event_outbox WHERE repository_id=?",
                Long.class, id)).isZero();
    }

    @Test
    void aDisconnectWaitingOnALockRollsBackWhenTheGatewayDeadlinePasses() throws Exception {
        UUID id = UUID.fromString(JSON.readTree(call(gateway, "POST", REPOSITORIES, OWNER_USER,
                register("acme/late-disconnect"), 201, null).body()).path("repository").path("id").asText());
        String path = REPOSITORIES + "/" + id;
        try (var lock = POSTGRES.createConnection("")) {
            lock.setAutoCommit(false);
            try (var statement = lock.prepareStatement("SELECT id FROM repositories WHERE id=? FOR UPDATE")) {
                statement.setObject(1, id);
                statement.executeQuery().close();
            }
            Instant deadline = Instant.now().plusSeconds(2);
            var request = HttpRequest.newBuilder(URI.create(base(owner) + path)).DELETE()
                    .header("Authorization", "Bearer " + OWNER_USER);
            RequestSignature.sign(INTERNAL_KEY, "gateway", "DELETE", path, deadline, "127.0.0.1",
                    name -> name.equals("Authorization") ? List.of("Bearer " + OWNER_USER) : List.of(), new byte[0])
                    .forEach(request::header);
            var pending = HTTP.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString());
            boolean waiting = false;
            while (Instant.now().isBefore(deadline)) {
                waiting |= jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock'",
                        Long.class) > 0;
                Thread.sleep(25);
            }
            lock.rollback();
            assertThat(waiting).as("the disconnect reached its write; early answer %s",
                    pending.isDone() ? pending.join().statusCode() + pending.join().body() : "none").isTrue();
            assertThat(pending.get(6, java.util.concurrent.TimeUnit.SECONDS).statusCode()).isEqualTo(503);
        }
        assertThat(jdbc.queryForObject("""
                SELECT disconnected_at IS NULL AND webhook_secret_ciphertext IS NOT NULL FROM repositories WHERE id=?
                """, Boolean.class, id)).isTrue();
    }

    private static UUID addLogJob(UUID repository, String run, Instant due) {
        UUID pipeline = jdbc.queryForObject("""
                INSERT INTO ci_pipelines (repository_id, pipeline_id, commit_sha, status)
                VALUES (?, ?, ?, 'FAILED') RETURNING id
                """, UUID.class, repository, run, "d".repeat(40));
        UUID failure = jdbc.queryForObject("""
                INSERT INTO ci_failures (pipeline_id, failure_key, stage_name, job_name, log_status)
                VALUES (?, 'example', 'build', 'test', 'PENDING') RETURNING id
                """, UUID.class, pipeline);
        jdbc.update("INSERT INTO ci_log_fetch_jobs (pipeline_id, failure_id, next_attempt_at) VALUES (?, ?, ?)",
                pipeline, failure, java.sql.Timestamp.from(due));
        return failure;
    }

    @Test
    void servesScopedTaskActivitySummariesAndChecksWithoutProviderInsideTransaction() throws Exception {
        String task = WORKSPACE_API + "/tasks/" + ARCHIVED_TASK;
        String checks = task + "/pull-requests/" + PR + "/checks";
        assertThat(JSON.readTree(call(gateway, "GET", task + "/pull-request?page=0", MEMBER, null, 200, null).body())
                .path("pullRequests").get(0).path("id").asText()).isEqualTo(PR.toString());
        var details = JSON.readTree(call(gateway, "GET", checks, MEMBER, null, 200, null).body());
        assertThat(details.path("reviewAvailability").asText()).isEqualTo("AVAILABLE");
        assertThat(details.path("checksAvailability").asText()).isEqualTo("AVAILABLE");
        assertThat(GITHUB_CALLS.get()).isGreaterThanOrEqualTo(4);
        call(gateway, "GET", checks.replace(PR.toString(), UUID.randomUUID().toString()), MEMBER, null, 404,
                "PULL_REQUEST_NOT_FOUND");
        call(gateway, "GET", task + "/pull-request?page=50", MEMBER, null, 400, "VALIDATION_FAILED");
        call(gateway, "GET", task.replace(ARCHIVED_TASK.toString(), UUID.randomUUID().toString()) + "/pull-request",
                MEMBER, null, 404, "TASK_NOT_FOUND");
        var activity = JSON.readTree(call(gateway, "GET", task + "/activity", MEMBER, null, 200, null).body());
        assertThat(activity.path("pullRequests").get(0).path("prNumber").asInt()).isEqualTo(5);
        var summary = JSON.readTree(call(gateway, "GET",
                WORKSPACE_API + "/task-summaries?taskIds=" + ARCHIVED_TASK, MEMBER, null, 200, null).body());
        assertThat(summary.path("items").get(0).path("taskId").asText()).isEqualTo(ARCHIVED_TASK.toString());
        var hiddenActivity = JSON.readTree(call(gateway, "GET", API + FOREIGN_WORKSPACE + "/tasks/"
                + ARCHIVED_TASK + "/activity", FOREIGN_USER, null, 200, null).body());
        assertThat(hiddenActivity.path("pullRequests")).isEmpty();
        var hiddenSummary = JSON.readTree(call(gateway, "GET", API + FOREIGN_WORKSPACE + "/task-summaries?taskIds="
                + ARCHIVED_TASK, FOREIGN_USER, null, 200, null).body());
        assertThat(hiddenSummary.path("items")).isEmpty();

        for (String path : List.of(REPOSITORIES, task + "/pull-request", task + "/activity",
                checks, WORKSPACE_API + "/task-summaries?taskIds=" + ARCHIVED_TASK)) {
            call(gateway, "GET", path, FOREIGN_USER, null, 404, "WORKSPACE_NOT_FOUND");
        }
        call(gateway, "POST", REPOSITORIES, FOREIGN_USER, register("acme/foreign"), 404, "WORKSPACE_NOT_FOUND");
        call(gateway, "POST", REPOSITORIES + "/" + LINKED_REPO + "/test", FOREIGN_USER, null, 404, "WORKSPACE_NOT_FOUND");
        call(gateway, "DELETE", REPOSITORIES + "/" + LINKED_REPO, FOREIGN_USER, null, 404, "WORKSPACE_NOT_FOUND");
        call(gateway, "POST", API + FOREIGN_WORKSPACE + "/repositories/" + LINKED_REPO + "/test",
                FOREIGN_USER, null, 404, "REPOSITORY_NOT_FOUND");
    }

    @Test
    void rejectsPublicWebhookClosedRoutesAndWritesWithUnavailableOrRevokedAuth() throws Exception {
        String hook = "/api/v1/gitci/webhook/github";
        call(gateway, "POST", hook, OWNER_USER, "{}", 404, null);
        call(owner, "POST", hook, OWNER_USER, "{}", 403, "ROUTE_CLOSED");
        call(owner, "POST", REPOSITORIES + "/" + LINKED_REPO + "/rotate-secret", OWNER_USER, null, 403, "ROUTE_CLOSED");
        call(owner, "POST", "/api/v1/gitci/failures/cluster", OWNER_USER, "{}", 403, "ROUTE_CLOSED");

        try {
            AUTH_FAILED.set(true);
            call(gateway, "POST", REPOSITORIES, OWNER_USER, register("acme/auth-failure"), 503, null);
            AUTH_FAILED.set(false);
            SESSION_REVOKED.set(true);
            call(gateway, "POST", REPOSITORIES, OWNER_USER, register("acme/auth-failure"), 401, null);
        } finally {
            AUTH_FAILED.set(false);
            SESSION_REVOKED.set(false);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM repositories WHERE name='acme/auth-failure'",
                Long.class)).isZero();
    }

    @Test
    void aRemovedOrLoweredMemberLosesTheirRightsOnTheNextRequest() throws Exception {
        String activity = "/api/v1/gitci/workspaces/" + WORKSPACE + "/tasks/" + ARCHIVED_TASK + "/activity";
        String test = REPOSITORIES + "/" + UUID.randomUUID() + "/test";
        try {
            call(gateway, "GET", REPOSITORIES, ADMIN, null, 200, null);
            CHANGED_ROLES.put(ADMIN, Optional.of("MEMBER"));
            call(gateway, "GET", REPOSITORIES, ADMIN, null, 403, "WORKSPACE_ADMIN_REQUIRED");
            call(gateway, "GET", activity, ADMIN, null, 200, null);

            CHANGED_ROLES.put(ADMIN, Optional.empty());
            for (String path : List.of(REPOSITORIES, activity)) {
                call(gateway, "GET", path, ADMIN, null, send(gateway, "GET", path, FOREIGN_USER), null);
                assertThat(send(gateway, "GET", path, ADMIN)).isIn(403, 404);
            }
            assertThat(send(gateway, "POST", test, ADMIN)).isIn(403, 404);

            // After a transfer the old owner is an admin, and testing or disconnecting a repository needs the owner.
            call(gateway, "POST", test, OWNER_USER, null, 404, null);
            CHANGED_ROLES.put(OWNER_USER, Optional.of("ADMIN"));
            call(gateway, "POST", test, OWNER_USER, null, 403, null);
            call(gateway, "DELETE", REPOSITORIES + "/" + LINKED_REPO, OWNER_USER, null, 403, null);
        } finally {
            CHANGED_ROLES.clear();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM repositories WHERE id=?", Long.class, LINKED_REPO)).isOne();
    }

    private static int send(ServletWebServerApplicationContext server, String method, String path, UUID actor)
            throws IOException, InterruptedException {
        return HTTP.send(HttpRequest.newBuilder(URI.create(base(server) + path)).header("Authorization", "Bearer " + actor)
                .method(method, HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding())
                .statusCode();
    }

    private static String register(String repo) {
        return """
                {"repository":"%s","boardId":"%s"}
                """.formatted(repo, BOARD);
    }

    private static void seedPullRequest() {
        String cipher = GitCiOfflineBindingCommand.encryptCanonicalEnvelope(
                LINKED_REPO, UUID.randomUUID().toString(), REPOSITORY_KEY);
        jdbc.update("""
                INSERT INTO repositories (id, workspace_id, board_id, provider, remote_repo_id, name,
                        repository_url, webhook_secret_ciphertext, webhook_secret_key_version)
                VALUES (?, ?, ?, 'GITHUB', '81', 'acme/linked', 'https://github.com/acme/linked', ?, 1)
                """, LINKED_REPO, WORKSPACE, BOARD, cipher);
        jdbc.update("""
                INSERT INTO pull_requests (id, repository_id, pr_number, title, source_branch, target_branch, status, pr_url)
                VALUES (?, ?, 5, 'Add coverage', 'topic', 'main', 'OPEN', 'https://github.com/acme/linked/pull/5')
                """, PR, LINKED_REPO);
        jdbc.update("""
                INSERT INTO git_pull_request_task_links (pull_request_id, task_id, source_kind)
                VALUES (?, ?, 'TITLE')
                """, PR, ARCHIVED_TASK);
    }

    private static UUID addPendingCommitDelivery(UUID repository) {
        UUID event = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO git_domain_event_outbox (id, repository_id, task_id, event_type, git_object_key,
                        repo, occurred_at, workspace_id)
                VALUES (?, ?, ?, 'git.commit_linked', '0123456789abcdef0123456789abcdef01234567', 'acme/new-repo', now(), ?)
                """, event, repository, ARCHIVED_TASK, WORKSPACE);
        jdbc.update("INSERT INTO split_transport_deliveries (event_id, destination, sequence_number) VALUES (?, 'board', 1)",
                event);
        return event;
    }

    private static ServletWebServerApplicationContext start(String service, Map<String, Object> supplied, String... args) {
        var app = new SpringApplication(Management.class);
        var defaults = new HashMap<String, Object>(Management.defaults(service));
        defaults.putAll(Map.of("server.port", 0, "management.server.port", -1, "spring.main.banner-mode", "off"));
        app.setDefaultProperties(defaults);
        app.addInitializers(context -> {
            var beans = context.getBeanFactory();
            beans.registerSingleton("ready", (BooleanSupplier) () -> true);
            beans.registerSingleton("onShutdown", (Runnable) () -> {});
            beans.registerSingleton("splitMeters", new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            supplied.forEach(beans::registerSingleton);
            if (service.equals("gitci")) GitciApplication.registerRest(runtime, beans);
        });
        return (ServletWebServerApplicationContext) app.run(args);
    }

    private static String base(ServletWebServerApplicationContext server) {
        return "http://127.0.0.1:" + server.getWebServer().getPort();
    }

    private static HttpResponse<String> call(ServletWebServerApplicationContext server, String method,
            String path, UUID actor, String body, int status, String code) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(base(server) + path))
                .header("Authorization", "Bearer " + actor)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) request.header("Content-Type", "application/json");
        var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s", method, path).isEqualTo(status);
        if (code != null) assertThat(JSON.readTree(response.body()).path("code").asText()).isEqualTo(code);
        return response;
    }

    private static final class Decisions implements InternalAuthDecisionService {
        @Override
        public AuthDecisionResponse evaluate(AuthDecisionRequest request) {
            Instant now = Instant.now();
            // Revoked after the gateway checked the session, so only the owner can notice.
            if (SESSION_REVOKED.get() && !"gateway".equals(request.callerService())) {
                return AuthDecisionResponse.deny(AuthDecisionStatus.DENY_REVOKED, 401,
                        AuthDecisionResponse.CODE_SESSION_REVOKED, now);
            }
            return AuthDecisionResponse.allow(UUID.fromString(request.presentedCredential()), UUID.randomUUID(), 0,
                    request.targetWorkspaceId(), request.callerService(), request.assertionId(), now, now.plusSeconds(3));
        }

        @Override public boolean isPreboundOAuthIdentityAllowed(long id, String email) { return false; }
        @Override public void revokeSessionFamily(UUID user, UUID session) { }
        @Override public void revokeAllUserSessions(UUID user) { }
    }

    private static final class Memberships implements MembershipReads {
        @Override
        public Optional<String> role(UUID userId, UUID workspaceId) {
            if (AUTH_FAILED.get()) throw new IllegalStateException("Test Auth role read unavailable");
            if (userId.equals(FOREIGN_USER)) {
                return workspaceId.equals(FOREIGN_WORKSPACE) ? Optional.of("OWNER") : Optional.empty();
            }
            if (!workspaceId.equals(WORKSPACE)) return Optional.empty();
            if (CHANGED_ROLES.containsKey(userId)) return CHANGED_ROLES.get(userId);
            return Optional.of(userId.equals(OWNER_USER) ? "OWNER" : userId.equals(ADMIN) ? "ADMIN" : "MEMBER");
        }

        @Override public List<WorkspaceItem> workspaces(UUID userId) { throw new UnsupportedOperationException(); }
        @Override public Set<UUID> members(UUID workspaceId, List<UUID> userIds) { throw new UnsupportedOperationException(); }
    }
}
