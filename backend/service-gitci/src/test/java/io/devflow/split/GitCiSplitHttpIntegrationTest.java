package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.devflow.gitci.internal.SplitGitHubChecksStub;
import io.devflow.gitci.internal.StubGitHub;
import io.devflow.split.contract.auth.AuthDecisionRequest;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.AuthDecisionStatus;
import io.devflow.split.contract.auth.InternalAuthDecisionService;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import io.devflow.split.contract.transport.BrokerPublishStatus;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.gitci.GitCiLogFetchAndOutboxWorker;
import io.devflow.split.gitci.GitCiOfflineBindingCommand;
import io.devflow.split.gitci.GitCiOutboxRelayWorker;
import io.devflow.split.gitci.GitCiScopedReadGateway;
import io.devflow.split.gitci.GitHubLogSource;
import io.devflow.split.gitci.GitHubRawWebhookVerifier;
import io.devflow.split.gitci.SplitCiFailureClusterRecoveryService;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.FixedDelayTask;
import org.testcontainers.containers.PostgreSQLContainer;

@ExtendWith(OutputCaptureExtension.class)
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
    private static final String CLUSTERS = "/api/v1/gitci/failures/clusters";
    private static final String CLUSTER = "/api/v1/gitci/failures/cluster";
    private static final String FAILED_EVENTS = WORKSPACE_API + "/outbox/failed";
    private static final String WAITING = WORKSPACE_API + "/failure-resolutions";
    private static final String HOOK = "/api/v1/gitci/webhook/github";
    private static final GitCiScopedReadGateway BOARD_SERVICE = mock(GitCiScopedReadGateway.class);

    @TempDir static Path temp;
    private static JdbcTemplate jdbc;
    private static DriverManagerDataSource runtime;
    private static HttpServer boardReads;
    private static List<String> ownerArgs;
    private static List<String> gatewayArgs;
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
        // As provision.sh does.
        jdbc.execute("GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO gitci_runtime");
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
        ownerArgs = List.of(authUrl, key, "--devflow.split.gitci-key-file=" + repositoryKey,
                "--devflow.split.board-reads-url=http://127.0.0.1:" + boardReads.getAddress().getPort());
        gatewayArgs = List.of(authUrl, key);
        owner = startOwner("--GITCI_PUBLIC_BASE_URL=" + CALLBACK_ORIGIN, "--devflow.gitci.resolutions.enabled=true");
        gateway = startGateway(owner);
    }

    private static ServletWebServerApplicationContext startOwner(String... more) throws Exception {
        var args = new ArrayList<>(ownerArgs);
        args.addAll(List.of(more));
        return start("gitci", Map.of("signedWebhookService", new SplitGitHubWebhookService(runtime,
                        new GitHubRawWebhookVerifier(runtime, REPOSITORY_KEY), BOARD_SERVICE),
                "testGitHubPullRequestReader", SplitGitHubChecksStub.reader(LINKED_REPO, GITHUB_CALLS)),
                args.toArray(String[]::new));
    }

    private static ServletWebServerApplicationContext startGateway(ServletWebServerApplicationContext target) {
        var args = new ArrayList<>(gatewayArgs);
        args.add("--devflow.split.gitci-url=" + base(target));
        return start("", Map.of(), args.toArray(String[]::new));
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

    @AfterEach
    void sendWaitingEvents() throws Exception {
        var broker = mock(RabbitMqSplitBroker.class);
        when(broker.publishMandatory(any())).thenReturn(BrokerPublishStatus.CONFIRMED);
        new GitCiOutboxRelayWorker(runtime, broker).relayPending(Instant.now().plusSeconds(3600), 100);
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
        assertThat(diagnosis.path("result").asText()).isEqualTo("WAITING_FOR_PING");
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
    void rejectsUnsignedCallersClosedRoutesAndWritesWithUnavailableOrRevokedAuth() throws Exception {
        call(owner, "POST", HOOK, OWNER_USER, "{}", 403, "FORGED_INTERNAL_CALLER");
        call(owner, "POST", "/api/v1/gitci/webhooks/git", OWNER_USER, "{}", 403, "ROUTE_CLOSED");
        call(owner, "POST", "/api/v1/gitci/webhooks/ci", OWNER_USER, "{}", 403, "ROUTE_CLOSED");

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
    void onlyTheRepositorySecretOpensTheWebhookAndEveryRefusalLooksTheSame() throws Exception {
        var repo = connect("acme/signed");
        byte[] push = push(901, "main", "0".repeat(39) + "1", "No task here");
        String signature = sign(push, repo.secret());
        byte[] changed = push.clone();
        changed[changed.length - 3] ^= 1;

        var refusals = new ArrayList<HttpResponse<String>>();
        refusals.add(deliver(repo.id(), "push", "changed-byte", signature, changed));
        refusals.add(deliver(repo.id(), "push", "wrong-secret", sign(push, "another-secret"), push));
        refusals.add(deliver(UUID.randomUUID(), "push", "unknown-repo", signature, push));
        refusals.add(deliver(repo.id(), "push", "no-signature", null, push));
        refusals.add(deliver(repo.id(), "push", "sha1", "sha1=" + "0".repeat(40), push));
        byte[] notJson = "{".getBytes(StandardCharsets.UTF_8);
        // Neither the content nor the other headers are judged before the sender is known.
        refusals.add(deliver(repo.id(), "push", "not-json", "sha256=" + "0".repeat(64), notJson));
        refusals.add(deliver(repo.id(), "Bad Event", "bad delivery", "sha256=" + "0".repeat(64), push));
        // Signed with the right secret, but the body names a repository that is not connected here.
        byte[] other = push(902, "main", "0".repeat(39) + "1", "No task here");
        call(gateway, "DELETE", REPOSITORIES + "/" + connect("acme/gone").id(), OWNER_USER, null, 204, null);
        UUID gone = jdbc.queryForObject("SELECT id FROM repositories WHERE name='acme/gone'", UUID.class);
        refusals.add(deliver(gone, "push", "disconnected", signature, push));
        for (var refusal : refusals) {
            assertThat(refusal.statusCode()).isEqualTo(401);
            assertThat(refusal.body()).isEqualTo(refusals.getFirst().body());
            assertThat(JSON.readTree(refusal.body()).path("code").asText()).isEqualTo("WEBHOOK_UNAUTHORIZED");
        }
        assertStored(repo.id(), 0, 0);

        jdbc.update("UPDATE repositories SET remote_repo_id='901' WHERE id=?", repo.id());
        assertThat(deliver(repo.id(), "push", "other-repo", sign(other, repo.secret()), other).statusCode()).isEqualTo(401);
        assertThat(deliver(repo.id(), "push", "bad-json", sign(notJson, repo.secret()), notJson).statusCode()).isEqualTo(400);
        assertStored(repo.id(), 0, 2);
        assertThat(deliver(repo.id(), "push", "accepted", signature, push).statusCode()).isEqualTo(204);
        assertStored(repo.id(), 1, 3);
    }

    @Test
    void refusesOtherSelectorsAndMediaTypes() throws Exception {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        for (String query : List.of("", "?repositoryId=", "?repositoryId=1-1-1-1-1", "?repositoryId=x",
                "?repositoryId=" + LINKED_REPO + "&repositoryId=" + LINKED_REPO, "?repositoryId=" + LINKED_REPO + "&a=b")) {
            var refused = HTTP.send(webhook(gateway, query, body).header("Content-Type", "application/json").build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(refused.statusCode()).as(query).isEqualTo(400);
            assertThat(refused.body()).contains("WEBHOOK_INVALID_SELECTOR");
        }
        for (String media : List.of("application/x-www-form-urlencoded", "text/plain", "application/json;charset=latin1")) {
            var refused = HTTP.send(webhook(gateway, "?repositoryId=" + LINKED_REPO, body).header("Content-Type", media)
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(refused.statusCode()).as(media).isEqualTo(415);
        }
    }

    @Test
    void aRepeatedDeliveryOrARedeliveredBodyHasNoSecondEffect() throws Exception {
        var repo = connected("acme/redelivery", 911);
        UUID task = UUID.randomUUID();
        boardKnows("T-021", task);
        byte[] push = push(911, "main", "a".repeat(40), "T-021 First");
        String signature = sign(push, repo.secret());
        assertThat(deliver(repo.id(), "push", "first", signature, push).statusCode()).isEqualTo(204);
        assertThat(deliver(repo.id(), "push", "first", signature, push).statusCode()).isEqualTo(204);
        // GitHub's "Redeliver" may send the same bytes under a new delivery ID.
        assertThat(deliver(repo.id(), "push", "second", signature, push).statusCode()).isEqualTo(204);
        assertStored(repo.id(), 1, 2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM git_domain_event_outbox WHERE repository_id=?",
                Long.class, repo.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM git_commits WHERE repository_id=?",
                Long.class, repo.id())).isEqualTo(1);

        byte[] different = push(911, "main", "b".repeat(40), "Another body");
        var conflict = deliver(repo.id(), "push", "first", sign(different, repo.secret()), different);
        assertThat(conflict.statusCode()).isEqualTo(409);
        assertThat(conflict.body()).contains("WEBHOOK_DELIVERY_CONFLICT");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM git_commits WHERE repository_id=?",
                Long.class, repo.id())).isEqualTo(1);

        byte[] parallel = push(911, "main", "c".repeat(40), "T-021 Parallel");
        String parallelSignature = sign(parallel, repo.secret());
        var answers = IntStream.range(0, 6).mapToObj(i -> CompletableFuture.supplyAsync(() ->
                deliverUnchecked(repo.id(), "push", "parallel-" + i, parallelSignature, parallel))).toList();
        assertThat(answers.stream().map(CompletableFuture::join)).containsOnly(204);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM git_domain_event_outbox WHERE repository_id=?",
                Long.class, repo.id())).isEqualTo(2);
    }

    @Test
    void aSignedPingStoresTheGitHubIdOfANewAndOfAReconnectedRepository() throws Exception {
        var repo = connect("acme/pinged");
        byte[] push = push(921, "main", "d".repeat(40), "Too early");
        assertThat(deliver(repo.id(), "push", "early", sign(push, repo.secret()), push).statusCode()).isEqualTo(401);
        byte[] foreign = ping(921, "someone/else");
        assertThat(deliver(repo.id(), "ping", "foreign", sign(foreign, repo.secret()), foreign).statusCode()).isEqualTo(401);
        byte[] empty = "{\"repository\":{\"id\":921,\"full_name\":\"acme/pinged\"}}".getBytes(StandardCharsets.UTF_8);
        assertThat(deliver(repo.id(), "ping", "empty", sign(empty, repo.secret()), empty).statusCode()).isEqualTo(400);
        assertThat(remoteId(repo.id())).isNull();
        assertThat(connection(repo.id()).path("status").asText()).isEqualTo("PENDING");

        byte[] ping = ping(921, "Acme/Pinged");
        assertThat(deliver(repo.id(), "ping", "unsigned", sign(ping, "another-secret"), ping).statusCode()).isEqualTo(401);
        assertThat(remoteId(repo.id())).isNull();
        var answer = deliver(repo.id(), "ping", "ping-1", sign(ping, repo.secret()), ping);
        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(answer.body()).path("status").asText()).isEqualTo("ok");
        assertThat(remoteId(repo.id())).isEqualTo("921");
        assertThat(connection(repo.id()).path("verified").asBoolean()).isTrue();
        assertThat(test(gateway, repo.id())).isEqualTo("READY");
        assertThat(deliver(repo.id(), "ping", "ping-2", sign(ping, repo.secret()), ping).statusCode()).isEqualTo(204);

        call(gateway, "DELETE", REPOSITORIES + "/" + repo.id(), OWNER_USER, null, 204, null);
        var again = connect("acme/pinged");
        assertThat(again.id()).isEqualTo(repo.id());
        assertThat(test(gateway, repo.id())).isEqualTo("WAITING_FOR_PING");
        assertThat(deliver(repo.id(), "ping", "old", sign(ping, repo.secret()), ping).statusCode()).isEqualTo(401);
        assertThat(remoteId(repo.id())).isNull();
        // The same GitHub hook sends the same ping body again, only signed with the new secret.
        assertThat(deliver(repo.id(), "ping", "ping-3", sign(ping, again.secret()), ping).statusCode()).isEqualTo(200);
        assertThat(remoteId(repo.id())).isEqualTo("921");
        assertThat(test(gateway, repo.id())).isEqualTo("READY");
    }

    @Test
    void rotationShowsTheNewSecretOnceAndTheOldOneEndsWithItsGracePeriod() throws Exception {
        var repo = connected("acme/rotated", 931);
        String path = REPOSITORIES + "/" + repo.id() + "/rotate-secret";
        call(gateway, "POST", path, MEMBER, null, 403, "WORKSPACE_ADMIN_REQUIRED");
        call(gateway, "POST", path, FOREIGN_USER, null, 404, "WORKSPACE_NOT_FOUND");
        call(gateway, "POST", API + FOREIGN_WORKSPACE + "/repositories/" + repo.id() + "/rotate-secret", FOREIGN_USER,
                null, 404, "REPOSITORY_NOT_FOUND");
        call(gateway, "POST", REPOSITORIES + "/" + UUID.randomUUID() + "/rotate-secret", ADMIN, null, 404,
                "REPOSITORY_NOT_FOUND");
        assertThat(previousValidUntil(repo.id())).isNull();

        var log = new ListAppender<ILoggingEvent>();
        log.start();
        var root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        root.addAppender(log);
        String second;
        String third;
        try {
            var response = call(gateway, "POST", path, ADMIN, null, 200, null);
            assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
            second = JSON.readTree(response.body()).path("webhookSecret").asText();
            assertThat(second).matches("[A-Za-z0-9_-]{43}").isNotEqualTo(repo.secret());
            assertThat(previousValidUntil(repo.id())).isBetween(Instant.now().plusSeconds(23 * 3600 + 3000),
                    Instant.now().plusSeconds(24 * 3600));
            assertThat(call(gateway, "GET", REPOSITORIES, OWNER_USER, null, 200, null).body())
                    .doesNotContain(second).doesNotContain(repo.secret()).doesNotContain("v1:1:");

            assertAccepted(repo, second, 201, "new secret");
            assertAccepted(repo, repo.secret(), 202, "old secret inside its 24 hours");
            jdbc.update("UPDATE repositories SET previous_secret_valid_until=now() - interval '1 second' WHERE id=?", repo.id());
            assertRefused(repo, repo.secret(), 203, "old secret after its 24 hours");
            assertAccepted(repo, second, 204, "new secret");

            // Only one older secret is kept, so a second rotation ends the first one at once.
            third = JSON.readTree(call(gateway, "POST", path, OWNER_USER, null, 200, null).body())
                    .path("webhookSecret").asText();
            assertRefused(repo, repo.secret(), 205, "secret before last");
            assertAccepted(repo, second, 206, "previous secret");
            assertAccepted(repo, third, 207, "current secret");
        } finally {
            root.detachAppender(log);
        }
        var logged = log.list.stream().map(event -> event.getFormattedMessage() + event.getMDCPropertyMap()
                + (event.getThrowableProxy() == null ? "" : event.getThrowableProxy().getMessage())).toList();
        assertThat(logged).anyMatch(line -> line.contains("AUDIT gitci.repository.rotate"));
        for (String secret : List.of(repo.secret(), second, third)) {
            assertThat(logged).noneMatch(line -> line.contains(secret));
        }
    }

    @Test
    void aRotationDuringADeliveryDoesNotLoseIt() throws Exception {
        var repo = connected("acme/rotate-race", 941);
        when(BOARD_SERVICE.resolveTaskReferences(WORKSPACE, BOARD, List.of("T-041"))).thenAnswer(first -> {
            call(gateway, "POST", REPOSITORIES + "/" + repo.id() + "/rotate-secret", OWNER_USER, null, 200, null);
            return Map.of();
        }).thenReturn(Map.of());
        byte[] push = push(941, "main", "e".repeat(40), "T-041 Racing");
        assertThat(deliver(repo.id(), "push", "racing", sign(push, repo.secret()), push).statusCode()).isEqualTo(204);
        assertStored(repo.id(), 1, 1);
    }

    @Test
    void withoutAPublicAddressTheReceiverIsReportedAndKeptClosed() throws Exception {
        var repo = connected("acme/no-address", 951);
        byte[] push = push(951, "main", "f".repeat(40), "No address");
        try (var closedOwner = startOwner("--GITCI_PUBLIC_BASE_URL="); var closedGateway = startGateway(closedOwner)) {
            assertThat(test(closedGateway, repo.id())).isEqualTo("RECEIVER_DISABLED");
            var refused = HTTP.send(webhook(closedGateway, "?repositoryId=" + repo.id(), push)
                    .header("Content-Type", "application/json").header("X-GitHub-Event", "push")
                    .header("X-GitHub-Delivery", "closed").header("X-Hub-Signature-256", sign(push, repo.secret()))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(refused.statusCode()).isEqualTo(503);
            assertThat(refused.body()).contains("WEBHOOK_UNAVAILABLE");
        }
        assertStored(repo.id(), 0, 0);
        assertThat(test(gateway, repo.id())).isEqualTo("READY");
    }

    @Test
    void aFloodOfUnsignedDeliveriesIsSlowedDown() throws Exception {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        try (var floodedOwner = startOwner("--GITCI_PUBLIC_BASE_URL=" + CALLBACK_ORIGIN);
                var floodedGateway = startGateway(floodedOwner)) {
            var request = webhook(floodedGateway, "?repositoryId=" + LINKED_REPO, body)
                    .header("Content-Type", "application/json").build();
            var answers = IntStream.range(0, 200).parallel().mapToObj(i -> {
                try {
                    return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
                } catch (Exception failed) {
                    throw new IllegalStateException(failed);
                }
            }).toList();
            assertThat(answers).extracting(HttpResponse::statusCode).contains(401, 429).doesNotContain(500);
            var slowed = answers.stream().filter(answer -> answer.statusCode() == 429).findFirst().orElseThrow();
            assertThat(slowed.headers().firstValue("Retry-After")).contains("5");
            assertThat(slowed.body()).contains("WEBHOOK_RATE_LIMITED");
        }
    }

    @Test
    void oneRepositoryCannotUseTheWholeReceiver() throws Exception {
        var repo = connected("acme/busy", 991);
        byte[] push = push(991, "main", "3".repeat(40), "Busy");
        var asked = new ArrayList<UUID>();
        var service = new SplitGitHubWebhookService(runtime, new GitHubRawWebhookVerifier(runtime, REPOSITORY_KEY),
                BOARD_SERVICE, (workspace, tasks) -> { }, id -> !asked.add(id));
        assertThat(service.handleWebhook(repo.id(), "push", "unsigned", sign(push, "another-secret"), "application/json",
                push, Instant.now()).httpStatus()).isEqualTo(401);
        assertThat(asked).isEmpty();
        assertThat(service.handleWebhook(repo.id(), "push", "busy", sign(push, repo.secret()), "application/json",
                push, Instant.now()).httpStatus()).isEqualTo(429);
        assertThat(asked).containsExactly(repo.id());
        assertStored(repo.id(), 0, 0);
        // The service that the runtime builds has the quota of the monolith: 60 at once.
        var wired = GitCiRuntime.webhookService(runtime, REPOSITORY_KEY, BOARD_SERVICE, (workspace, tasks) -> { });
        var statuses = new ArrayList<Integer>();
        for (int i = 0; i < 100; i++) {
            statuses.add(wired.handleWebhook(repo.id(), "push", "wired", sign(push, repo.secret()), "application/json",
                    push, Instant.now()).httpStatus());
        }
        assertThat(statuses.subList(0, 60)).containsOnly(204);
        assertThat(statuses).contains(429);
    }

    @Test
    void aVeryLongCommitMessageIsCutAndThePushIsKept() throws Exception {
        var repo = connected("acme/wordy", 993);
        // The limit of the column falls inside a character of three bytes.
        byte[] push = push(993, "main", "5".repeat(40), "ab" + "\u1ec7".repeat(30_000));
        assertThat(deliver(repo.id(), "push", "wordy", sign(push, repo.secret()), push).statusCode()).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT message FROM git_commits WHERE repository_id=?", String.class, repo.id()))
                .isEqualTo("ab" + "\u1ec7".repeat(21_844));
    }

    @Test
    void acceptsBodiesUpToOneMebibyte() throws Exception {
        var repo = connected("acme/large", 992);
        byte[] push = push(992, "main", "4".repeat(40), "Large");
        byte[] largest = Arrays.copyOf(push, 1 << 20);
        Arrays.fill(largest, push.length, largest.length, (byte) ' ');
        assertThat(deliver(repo.id(), "push", "largest", sign(largest, repo.secret()), largest).statusCode()).isEqualTo(204);
        byte[] tooLarge = Arrays.copyOf(largest, largest.length + 1);
        tooLarge[largest.length] = ' ';
        assertThat(deliver(repo.id(), "push", "too-large", sign(tooLarge, repo.secret()), tooLarge).statusCode()).isEqualTo(413);
        assertStored(repo.id(), 1, 1);
    }

    @Test
    void withTheBrokerDownADeliveryIsAcceptedAndItsEventLeavesLater() throws Exception {
        var repo = connected("acme/broker-down", 961);
        UUID task = UUID.randomUUID();
        boardKnows("T-061", task);
        byte[] push = push(961, "main", "1".repeat(40), "T-061 Broker down");
        assertThat(deliver(repo.id(), "push", "broker-down", sign(push, repo.secret()), push).statusCode()).isEqualTo(204);
        String status = "SELECT status FROM git_domain_event_outbox WHERE repository_id=?";

        var broker = mock(RabbitMqSplitBroker.class);
        when(broker.publishMandatory(any())).thenReturn(BrokerPublishStatus.NACKED);
        var relay = new GitCiOutboxRelayWorker(runtime, broker);
        Instant now = Instant.now();
        while (relay.relayOne(now)) { }
        assertThat(jdbc.queryForObject(status, String.class, repo.id())).isEqualTo("PENDING");

        when(broker.publishMandatory(any())).thenReturn(BrokerPublishStatus.CONFIRMED);
        while (relay.relayOne(now.plusSeconds(60))) { }
        assertThat(jdbc.queryForObject(status, String.class, repo.id())).isEqualTo("PUBLISHED");
    }

    @Test
    void withoutBoardNothingIsStoredAndTheSameDeliveryWorksLater(CapturedOutput output) throws Exception {
        var repo = connected("acme/board-down", 971);
        when(BOARD_SERVICE.resolveTaskReferences(WORKSPACE, BOARD, List.of("T-071")))
                .thenThrow(new IllegalStateException("Owner read unavailable"));
        byte[] push = push(971, "main", "2".repeat(40), "T-071 Board down");
        var refused = deliver(repo.id(), "push", "board-down", sign(push, repo.secret()), push);
        assertThat(refused.statusCode()).isEqualTo(503);
        assertThat(refused.headers().firstValue("Retry-After")).contains("5");
        assertThat(UUID.fromString(refused.headers().firstValue(SplitAuthHeaders.HEADER_CORRELATION_ID).orElseThrow()))
                .isNotNull();
        assertThat(output.getOut()).contains("GitHub webhook unavailable repositoryId=" + repo.id());
        assertStored(repo.id(), 0, 1);
        assertThat(connection(repo.id()).path("status").asText()).isEqualTo("DEGRADED");
        assertThat(connection(repo.id()).path("recentFailureCount").asInt()).isEqualTo(1);

        Mockito.doReturn(Map.of()).when(BOARD_SERVICE).resolveTaskReferences(WORKSPACE, BOARD, List.of("T-071"));
        assertThat(deliver(repo.id(), "push", "board-down", sign(push, repo.secret()), push).statusCode()).isEqualTo(204);
        assertStored(repo.id(), 1, 1);
        assertThat(connection(repo.id()).path("status").asText()).isEqualTo("VERIFIED");
    }

    @Test
    void onlyTheCleanupAndGaugeJobsAreScheduledAndTheyKeepWhatIsCurrent() throws Exception {
        var jobs = owner.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks();
        assertThat(jobs).extracting(Object::toString).containsExactlyInAnyOrder(
                "io.devflow.gitci.internal.GitHubWebhookReceiptCleanup.clean",
                "io.devflow.gitci.internal.GitHubDeliveryAttemptCleanup.clean",
                "io.devflow.gitci.internal.GitCiRetentionJobs.cleanOutbox",
                "io.devflow.gitci.internal.GitCiRetentionJobs.expireFailureLogs",
                "io.devflow.gitci.internal.GitCiRetentionJobs.refreshQueueGauges",
                "io.devflow.gitci.internal.GitCiRetentionJobs.removeEmptyClusters");
        assertThat(jobs).extracting(job -> job.getTask() instanceof CronTask cron ? cron.getExpression()
                        : ((FixedDelayTask) job.getTask()).getIntervalDuration().toString())
                .containsExactlyInAnyOrder("0 0 4 * * *", "0 30 4 * * *", "0 15 4 * * *", "PT1M", "PT1M", "PT15S");
        assertThat(owner.getBean(ThreadPoolTaskScheduler.class).getScheduledThreadPoolExecutor().getCorePoolSize())
                .isEqualTo(1);

        var repo = connected("acme/cleanup", 981);
        var expired = connected("acme/cleanup-expired", 982);
        for (int days : List.of(6, 8, 29, 31)) {
            jdbc.update("INSERT INTO github_webhook_receipts (repository_id, delivery_id, payload_sha256, event_name, status,"
                    + " completed_at, created_at) VALUES (?, ?, ?, 'push', 'COMPLETED', now(), now() - make_interval(days => ?))",
                    repo.id(), "age-" + days, String.format("%064d", days), days);
            jdbc.update("INSERT INTO github_webhook_delivery_attempts (repository_id, delivery_id, event_name, outcome,"
                    + " occurred_at) VALUES (?, ?, 'push', 'PROCESSED', now() - make_interval(days => ?))",
                    repo.id(), "age-" + days, days);
        }
        for (var rotated : List.of(repo, expired)) {
            call(gateway, "POST", REPOSITORIES + "/" + rotated.id() + "/rotate-secret", OWNER_USER, null, 200, null);
        }
        jdbc.update("UPDATE repositories SET previous_secret_valid_until=now() - interval '1 second' WHERE id=?", expired.id());

        jobs.forEach(job -> job.getTask().getRunnable().run());
        assertThat(jdbc.queryForList("SELECT delivery_id FROM github_webhook_receipts WHERE repository_id=?",
                String.class, repo.id())).containsExactly("age-6");
        assertThat(jdbc.queryForList("SELECT delivery_id FROM github_webhook_delivery_attempts WHERE repository_id=?",
                String.class, repo.id())).containsExactlyInAnyOrder("age-6", "age-8", "age-29");
        String previous = "SELECT previous_webhook_secret_ciphertext IS NOT NULL FROM repositories WHERE id=?";
        assertThat(jdbc.queryForObject(previous, Boolean.class, repo.id())).isTrue();
        assertThat(jdbc.queryForObject(previous, Boolean.class, expired.id())).isFalse();
    }

    @Test
    void membersGroupFailuresByTheirTextAndTheGroupingRepeats() throws Exception {
        var repo = connected("acme/clusters", 8991);
        UUID first = readyFailure(repo.id(), "8001", stackTrace("2026-12-28T10:00:01Z", 41));
        UUID second = readyFailure(repo.id(), "8002", stackTrace("2026-12-28T10:05:09Z", 57));
        UUID other = readyFailure(repo.id(), "8003", "TypeError: total is not a function");
        // As for failures from before clustering.
        jdbc.update("DELETE FROM ci_failure_cluster_jobs WHERE failure_id IN (?, ?, ?)", first, second, other);
        String list = clusters(WORKSPACE, repo.id());
        assertThat(JSON.readTree(call(gateway, "GET", list, MEMBER, null, 200, null).body()).path("items")).isEmpty();

        for (UUID failure : List.of(first, second, other)) {
            for (int repeat = 0; repeat < 2; repeat++) {
                var queued = JSON.readTree(call(gateway, "POST", CLUSTER, MEMBER,
                        cluster(WORKSPACE, repo.id(), failure), 202, null).body());
                assertThat(queued.path("status").asText()).isEqualTo("PENDING");
                assertThat(queued.path("failureId").asText()).isEqualTo(failure.toString());
            }
        }
        assertThat(clusterJobs(repo.id())).isEqualTo(3);
        var recovery = new SplitCiFailureClusterRecoveryService(runtime);
        while (recovery.recoverOne(Instant.now().plusSeconds(5)) != null) { }

        var assigned = JSON.readTree(call(gateway, "POST", CLUSTER, ADMIN,
                cluster(WORKSPACE, repo.id(), second), 200, null).body());
        assertThat(assigned.path("status").asText()).isEqualTo("ASSIGNED");
        assertThat(assigned.path("method").asText()).isEqualTo("STACK_HASH");
        var page = call(gateway, "GET", list, MEMBER, null, 200, null);
        assertThat(page.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        var items = JSON.readTree(page.body()).path("items");
        assertThat(items).hasSize(2);
        for (var item : items) {
            boolean pair = item.path("clusterId").equals(assigned.path("clusterId"));
            assertThat(item.path("count").asInt()).isEqualTo(pair ? 2 : 1);
            assertThat(item.path("label").asText()).isEqualTo(pair ? "IllegalStateException" : "TypeError");
            assertThat(item.path("similarity").isNull()).as("no embedding was used").isTrue();
        }
        var small = JSON.readTree(call(gateway, "GET", list + "&page=1&size=1", MEMBER, null, 200, null).body());
        assertThat(small.path("items")).hasSize(1);
        assertThat(small.path("hasNext").asBoolean()).isFalse();
    }

    @Test
    void clustersHideForeignWorkspacesAndWriteNothingWithoutADecision() throws Exception {
        var repo = connected("acme/clusters-closed", 8992);
        UUID failure = readyFailure(repo.id(), "8101", stackTrace("2026-12-28T11:00:01Z", 41));
        jdbc.update("DELETE FROM ci_failure_cluster_jobs WHERE failure_id=?", failure);
        UUID unknown = UUID.randomUUID();
        for (UUID workspace : List.of(WORKSPACE, unknown)) {
            var listed = call(gateway, "GET", clusters(workspace, repo.id()), FOREIGN_USER, null, 404, "WORKSPACE_NOT_FOUND");
            var sent = call(gateway, "POST", CLUSTER, FOREIGN_USER, cluster(workspace, repo.id(), failure), 404,
                    "WORKSPACE_NOT_FOUND");
            assertThat(listed.body() + sent.body()).doesNotContain("acme", repo.id().toString());
        }
        // A real workspace of somebody else, and a repository that is not in the caller's own workspace.
        call(gateway, "GET", clusters(FOREIGN_WORKSPACE, repo.id()), MEMBER, null, 404, "WORKSPACE_NOT_FOUND");
        call(gateway, "GET", clusters(FOREIGN_WORKSPACE, repo.id()), FOREIGN_USER, null, 404, "REPOSITORY_NOT_FOUND");
        call(gateway, "GET", clusters(WORKSPACE, unknown), MEMBER, null, 404, "REPOSITORY_NOT_FOUND");
        call(gateway, "POST", CLUSTER, FOREIGN_USER, cluster(FOREIGN_WORKSPACE, repo.id(), failure), 404, null);
        call(gateway, "POST", CLUSTER, MEMBER, cluster(WORKSPACE, LINKED_REPO, failure), 404, "CI_FAILURE_NOT_FOUND");
        call(gateway, "GET", clusters(WORKSPACE, repo.id()) + "&size=51", MEMBER, null, 400, "VALIDATION_FAILED");
        call(gateway, "GET", clusters(WORKSPACE, repo.id()) + "&page=-1", MEMBER, null, 400, "VALIDATION_FAILED");
        call(gateway, "POST", CLUSTER, MEMBER, "{invalid", 400, null);
        call(gateway, "POST", CLUSTER, MEMBER, "{}", 400, "VALIDATION_FAILED");
        var anonymous = HttpRequest.newBuilder(URI.create(base(gateway) + clusters(WORKSPACE, repo.id()))).build();
        assertThat(HTTP.send(anonymous, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
        try {
            AUTH_FAILED.set(true);
            call(gateway, "GET", clusters(WORKSPACE, repo.id()), MEMBER, null, 503, null);
            call(gateway, "POST", CLUSTER, MEMBER, cluster(WORKSPACE, repo.id(), failure), 503, null);
        } finally {
            AUTH_FAILED.set(false);
        }
        assertThat(clusterJobs(repo.id())).isZero();

        UUID busy = UUID.randomUUID();
        String body = cluster(FOREIGN_WORKSPACE, repo.id(), failure);
        for (int sent = 0; sent < 20; sent++) call(gateway, "POST", CLUSTER, busy, body, 404, null);
        call(gateway, "POST", CLUSTER, busy, body, 429, null);
    }

    @Test
    void aTextAboutASolvedFailureIsApprovedAndShownAtTheNextFailureOfItsGroup() throws Exception {
        var repo = connected("acme/solved", 9191);
        UUID first = readyFailure(repo.id(), "8201", stackTrace("2026-12-28T12:00:01Z", 41));
        UUID next = readyFailure(repo.id(), "8202", stackTrace("2026-12-28T12:05:09Z", 57));
        call(gateway, "PUT", resolution(WORKSPACE, first), MEMBER, solved(null), 409, "CI_FAILURE_NOT_GROUPED");
        var recovery = new SplitCiFailureClusterRecoveryService(runtime);
        while (recovery.recoverOne(Instant.now().plusSeconds(5)) != null) { }

        var written = JSON.readTree(call(gateway, "PUT", resolution(WORKSPACE, first), MEMBER, solved(null), 200, null).body());
        int waitingVersion = written.path("version").asInt(-1);
        assertThat(written.path("status").asText()).isEqualTo("PENDING");
        assertThat(written.path("summary").asText()).isEqualTo("Set Java 21 in the workflow. [redacted]");
        assertThat(written.path("confirmedBy").asText()).isEqualTo(MEMBER.toString());
        assertThat(JSON.readTree(call(gateway, "GET", resolution(WORKSPACE, next), MEMBER, null, 200, null).body())
                .path("similar")).isEmpty();
        var waiting = call(gateway, "GET", WAITING, OWNER_USER, null, 200, null);
        assertThat(waiting.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        assertThat(JSON.readTree(waiting.body()).path("items").findValuesAsText("failureId")).contains(first.toString());
        call(gateway, "GET", WAITING, MEMBER, null, 403, "WORKSPACE_ADMIN_REQUIRED");

        String approval = "{\"version\":" + waitingVersion + "}";
        call(gateway, "POST", resolution(WORKSPACE, first) + "/approval", MEMBER, approval, 403, "WORKSPACE_ADMIN_REQUIRED");
        int approvedVersion = JSON.readTree(call(gateway, "POST", resolution(WORKSPACE, first) + "/approval", ADMIN, approval, 200,
                null).body()).path("version").asInt(-1);
        assertThat(approvedVersion).isGreaterThan(waitingVersion);
        call(gateway, "PUT", resolution(WORKSPACE, first), MEMBER, solved(approvedVersion), 409, "CI_RESOLUTION_APPROVED");
        var shown = JSON.readTree(call(gateway, "GET", resolution(WORKSPACE, next), MEMBER, null, 200, null).body());
        assertThat(shown.path("grouped").asBoolean()).isTrue();
        assertThat(shown.path("canApprove").asBoolean()).isFalse();
        assertThat(shown.path("similar")).hasSize(1);
        var source = shown.path("similar").get(0).path("source");
        assertThat(source.path("repositoryName").asText()).isEqualTo("acme/solved");
        assertThat(source.path("url").asText()).isEqualTo("https://github.com/acme/solved/actions/runs/8201/attempts/1");

        call(gateway, "DELETE", resolution(WORKSPACE, first) + "?version=" + waitingVersion, ADMIN, null, 409,
                "CI_RESOLUTION_CHANGED");
        for (int repeat = 0; repeat < 2; repeat++) {
            call(gateway, "DELETE", resolution(WORKSPACE, first) + "?version=" + approvedVersion, ADMIN, null, 204, null);
        }
        assertThat(JSON.readTree(call(gateway, "GET", resolution(WORKSPACE, next), MEMBER, null, 200, null).body())
                .path("similar")).isEmpty();
        // Written again, the failure never gets a number that somebody has read before.
        assertThat(JSON.readTree(call(gateway, "PUT", resolution(WORKSPACE, first), MEMBER, solved(null), 200, null).body())
                .path("version").asInt(-1)).isGreaterThan(approvedVersion);
        call(gateway, "POST", resolution(WORKSPACE, first) + "/approval", ADMIN, approval, 409, "CI_RESOLUTION_CHANGED");
    }

    @Test
    void aTextIsNeitherShownNorWrittenOutsideItsWorkspaceOrWithoutADecisionOfAuth() throws Exception {
        var repo = connected("acme/solved-closed", 9192);
        UUID failure = readyFailure(repo.id(), "8301", stackTrace("2026-12-28T13:00:01Z", 41));
        var recovery = new SplitCiFailureClusterRecoveryService(runtime);
        while (recovery.recoverOne(Instant.now().plusSeconds(5)) != null) { }
        String path = resolution(WORKSPACE, failure);
        for (String hidden : List.of(path, resolution(WORKSPACE, UUID.randomUUID()))) {
            call(gateway, "GET", hidden, FOREIGN_USER, null, 404, "WORKSPACE_NOT_FOUND");
            call(gateway, "PUT", hidden, FOREIGN_USER, solved(null), 404, "WORKSPACE_NOT_FOUND");
        }
        // An owner of another workspace, who names the failure in their own one.
        String own = resolution(FOREIGN_WORKSPACE, failure);
        call(gateway, "GET", own, FOREIGN_USER, null, 404, "CI_FAILURE_NOT_FOUND");
        call(gateway, "PUT", own, FOREIGN_USER, solved(null), 404, "CI_FAILURE_NOT_FOUND");
        call(gateway, "POST", own + "/approval", FOREIGN_USER, "{\"version\":0}", 404, "CI_FAILURE_NOT_FOUND");
        call(gateway, "DELETE", own + "?version=0", FOREIGN_USER, null, 404, "CI_FAILURE_NOT_FOUND");
        var anonymous = HttpRequest.newBuilder(URI.create(base(gateway) + path)).build();
        assertThat(HTTP.send(anonymous, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
        try {
            AUTH_FAILED.set(true);
            call(gateway, "GET", path, MEMBER, null, 503, null);
            call(gateway, "PUT", path, MEMBER, solved(null), 503, null);
            call(gateway, "GET", WAITING, OWNER_USER, null, 503, null);
        } finally {
            AUTH_FAILED.set(false);
        }
        assertThat(texts(failure)).isZero();

        int version = JSON.readTree(call(gateway, "PUT", path, MEMBER, solved(null), 200, null).body()).path("version").asInt(-1);
        UUID colleague = UUID.randomUUID();
        call(gateway, "PUT", path, colleague, solved(version), 403, "CI_RESOLUTION_NOT_YOURS");
        call(gateway, "PUT", path, ADMIN, solved(version + 7), 409, "CI_RESOLUTION_CHANGED");
        assertThat(jdbc.queryForObject("SELECT confirmed_by || '|' || version FROM ci_failure_resolutions WHERE failure_id=?",
                String.class, failure)).isEqualTo(MEMBER + "|" + version);
    }

    @Test
    void withoutTheSettingNoTextIsShownOrStored() throws Exception {
        try (var closed = startOwner(); var edge = startGateway(closed)) {
            String path = resolution(WORKSPACE, UUID.randomUUID());
            assertThat(JSON.readTree(call(edge, "GET", path, OWNER_USER, null, 200, null).body())).isEqualTo(JSON.readTree(
                    "{\"enabled\":false,\"grouped\":false,\"canApprove\":false,\"own\":null,\"similar\":[]}"));
            assertThat(JSON.readTree(call(edge, "GET", WAITING, OWNER_USER, null, 200, null).body())).isEqualTo(
                    JSON.readTree("{\"enabled\":false,\"items\":[],\"hasMore\":false}"));
            call(edge, "PUT", path, OWNER_USER, solved(null), 404, "CI_RESOLUTIONS_DISABLED");
            call(edge, "POST", path + "/approval", OWNER_USER, "{\"version\":0}", 404, "CI_RESOLUTIONS_DISABLED");
            call(edge, "DELETE", path + "?version=0", OWNER_USER, null, 404, "CI_RESOLUTIONS_DISABLED");
        }
    }

    private static String resolution(UUID workspace, UUID failure) {
        return API + workspace + "/failures/" + failure + "/resolution";
    }

    private static String solved(Integer version) {
        return "{\"summary\":\"Set Java 21 in the workflow. password=canary-value\",\"version\":" + version + "}";
    }

    private static int texts(UUID failure) {
        return jdbc.queryForObject("SELECT count(*) FROM ci_failure_resolutions WHERE failure_id=?", Integer.class, failure);
    }

    @Test
    void anAdminSendsAFailedEventAgainExactlyOnce() throws Exception {
        var repo = connected("acme/requeue", 8993);
        UUID event = failedEvent(repo.id(), "git.commit_linked");
        UUID foreign = failedEvent(foreignRepository(), "git.commit_linked");
        jdbc.update("UPDATE git_domain_event_outbox SET workspace_id=? WHERE id=?", FOREIGN_WORKSPACE, foreign);
        String requeue = FAILED_EVENTS + "/" + event + "/requeue";

        call(gateway, "GET", FAILED_EVENTS, MEMBER, null, 403, "WORKSPACE_ADMIN_REQUIRED");
        call(gateway, "POST", requeue, MEMBER, null, 403, "WORKSPACE_ADMIN_REQUIRED");
        call(gateway, "POST", FAILED_EVENTS + "/requeue", MEMBER, "{}", 403, "WORKSPACE_ADMIN_REQUIRED");
        for (UUID workspace : List.of(WORKSPACE, UUID.randomUUID())) {
            String path = API + workspace + "/outbox/failed";
            call(gateway, "GET", path, FOREIGN_USER, null, 404, "WORKSPACE_NOT_FOUND");
            call(gateway, "POST", path + "/" + event + "/requeue", FOREIGN_USER, null, 404, "WORKSPACE_NOT_FOUND");
            call(gateway, "POST", path + "/requeue", FOREIGN_USER, "{}", 404, "WORKSPACE_NOT_FOUND");
        }
        call(gateway, "GET", FAILED_EVENTS + "?size=51", ADMIN, null, 400, "VALIDATION_FAILED");
        call(gateway, "POST", FAILED_EVENTS + "/requeue", ADMIN, "{\"eventType\":\"bad.type\"}", 400, "VALIDATION_FAILED");
        call(gateway, "POST", FAILED_EVENTS + "/requeue", ADMIN, "{\"limit\":101}", 400, "VALIDATION_FAILED");
        call(gateway, "POST", FAILED_EVENTS + "/" + foreign + "/requeue", OWNER_USER, null, 404, "OUTBOX_EVENT_NOT_FOUND");
        try {
            AUTH_FAILED.set(true);
            call(gateway, "GET", FAILED_EVENTS, ADMIN, null, 503, null);
            call(gateway, "POST", requeue, ADMIN, null, 503, null);
        } finally {
            AUTH_FAILED.set(false);
        }
        assertThat(outboxState(event)).isEqualTo("FAILED|CONFIRMED|QUARANTINED");

        var listed = call(gateway, "GET", FAILED_EVENTS + "?repositoryId=" + repo.id(), ADMIN, null, 200, null);
        assertThat(JSON.readTree(listed.body()).path("totalElements").asInt()).isEqualTo(1);
        assertThat(JSON.readTree(listed.body()).path("items").path(0).path("id").asText()).isEqualTo(event.toString());
        assertThat(listed.body()).doesNotContain("canary", foreign.toString(), "author", "ACL_DENIED");

        var answers = IntStream.range(0, 6).mapToObj(ignored -> CompletableFuture.supplyAsync(
                () -> status("POST", requeue, OWNER_USER))).toList().stream().map(CompletableFuture::join).sorted().toList();
        assertThat(answers).containsExactly(200, 404, 404, 404, 404, 404);
        assertThat(outboxState(event)).isEqualTo("PENDING|CONFIRMED|PENDING");
        var broker = relayAll();
        verify(broker, times(1)).publishMandatory(argThat(sent -> sent.eventId().equals(event)));
        verify(broker).publishMandatory(argThat(sent -> sent.eventId().equals(event)
                && sent.destination().equals("notification")));
        assertThat(outboxState(event)).isEqualTo("PUBLISHED|CONFIRMED|CONFIRMED");
        call(gateway, "POST", requeue, OWNER_USER, null, 404, "OUTBOX_EVENT_NOT_FOUND");
        assertThat(outboxState(foreign)).isEqualTo("FAILED|CONFIRMED|QUARANTINED");
    }

    @Test
    void requeueingEveryFailedEventTwiceAtOnceSendsEachOnce() throws Exception {
        var repo = connected("acme/requeue-all", 8994);
        var events = new ArrayList<UUID>();
        for (int i = 0; i < 12; i++) events.add(failedEvent(repo.id(), i < 9 ? "git.pr_opened" : "git.pr_merged"));
        String filter = "{\"repositoryId\":\"%s\",\"eventType\":\"git.pr_opened\",\"limit\":%d}";
        var first = JSON.readTree(call(gateway, "POST", FAILED_EVENTS + "/requeue", ADMIN,
                filter.formatted(repo.id(), 2), 200, null).body());
        assertThat(first.path("requeuedIds")).extracting(JsonNode::asText)
                .containsExactlyInAnyOrder(events.get(0).toString(), events.get(1).toString());

        var answers = IntStream.range(0, 4).mapToObj(ignored -> CompletableFuture.supplyAsync(() -> {
            try {
                return JSON.readTree(call(gateway, "POST", FAILED_EVENTS + "/requeue", ADMIN,
                        filter.formatted(repo.id(), 100), 200, null).body());
            } catch (IOException | InterruptedException failed) {
                throw new IllegalStateException(failed);
            }
        })).toList().stream().map(CompletableFuture::join).toList();
        assertThat(answers.stream().mapToInt(answer -> answer.path("requeuedCount").asInt()).sum()).isEqualTo(7);
        var broker = relayAll();
        for (UUID event : events.subList(0, 9)) {
            verify(broker, times(1)).publishMandatory(argThat(sent -> sent.eventId().equals(event)));
        }
        for (UUID event : events.subList(9, 12)) {
            assertThat(outboxState(event)).isEqualTo("FAILED|CONFIRMED|QUARANTINED");
        }
    }

    @Test
    void retentionRemovesOnlyWhatIsOldAndFinished() throws Exception {
        var repo = connected("acme/retention", 8995);
        UUID done = readyFailure(repo.id(), "8201", stackTrace("2026-12-28T12:00:01Z", 41));
        relayAll();
        UUID sentOld = agedEvent(repo.id(), "PUBLISHED", 8);
        UUID sentRecent = agedEvent(repo.id(), "PUBLISHED", 6);
        UUID failedOld = agedEvent(repo.id(), "FAILED", 31);
        UUID failedRecent = agedEvent(repo.id(), "FAILED", 29);
        UUID waiting = agedEvent(repo.id(), "PENDING", 40);
        UUID running = agedEvent(repo.id(), "PROCESSING", 40);
        UUID unsent = readyFailure(repo.id(), "8202", stackTrace("2026-12-28T12:00:02Z", 42));
        UUID current = readyFailure(repo.id(), "8203", stackTrace("2026-12-28T12:00:03Z", 43));
        jdbc.update("""
                UPDATE ci_failures SET log_ready_at=now() - interval '2 days', log_expires_at=now() - interval '1 day'
                WHERE id IN (?, ?)
                """, done, unsent);
        UUID busy = UUID.randomUUID();
        jdbc.update("UPDATE ci_failure_cluster_jobs SET status='PROCESSING', claim_token=?, attempts=1,"
                + " lease_until=now() + interval '1 hour' WHERE failure_id=?", busy, done);
        var recovery = new SplitCiFailureClusterRecoveryService(runtime);
        while (recovery.recoverOne(Instant.now().plusSeconds(5)) != null) { }
        String used = "SELECT count(*) FROM ci_failure_clusters WHERE repository_id=?";
        assertThat(jdbc.queryForObject(used, Integer.class, repo.id())).isEqualTo(1);
        jdbc.update("INSERT INTO ci_failure_clusters (repository_id, member_count) VALUES (?, 1)", repo.id());

        owner.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks().stream()
                .filter(job -> job.toString().contains("GitCiRetentionJobs"))
                .forEach(job -> job.getTask().getRunnable().run());

        assertThat(stored(sentOld)).isEqualTo("0|0");
        // Later events of the same task wait for a failed one until somebody requeues it.
        for (UUID kept : List.of(sentRecent, failedOld, failedRecent, waiting, running)) assertThat(stored(kept)).isEqualTo("1|1");
        assertThat(logState(done)).isEqualTo("EXPIRED|true");
        assertThat(logState(unsent)).as("its event has not left yet").isEqualTo("READY|false");
        assertThat(logState(current)).isEqualTo("READY|false");
        assertThat(jdbc.queryForObject(used, Integer.class, repo.id())).as("only the empty group is gone").isEqualTo(1);

        // The group no longer needs the removed text.
        assertThat(jdbc.queryForObject("SELECT claim_token FROM ci_failure_cluster_jobs WHERE failure_id=?",
                UUID.class, done)).isEqualTo(busy);
        while (recovery.recoverOne(Instant.now().plusSeconds(7200)) != null) { }
        assertThat(jdbc.queryForObject("SELECT count(cluster_id) || '|' || count(DISTINCT cluster_id) FROM ci_failures"
                + " WHERE id IN (?, ?, ?)", String.class, done, unsent, current)).isEqualTo("3|1");
    }

    @Test
    void downloadsFromGitHubOnlyWhileTheRepositoryIsConnected() throws Exception {
        var covered = connected("acme/logs", 8996);
        var gone = connected("acme/logs-gone", 8997);
        var leaving = connected("acme/logs-leaving", 8998);
        var local = connected("acme/logs-local", 8999);
        String token = "canary1".repeat(6);
        Path tokens = Files.writeString(temp.resolve("github-tokens"), Stream.of(covered, gone, leaving)
                .map(repo -> repo.id() + " " + repo.remoteId() + " " + token).collect(Collectors.joining("\n")));
        try (var github = new StubGitHub(temp); var logs = github.logs(tokens)) {
            var worker = new GitCiLogFetchAndOutboxWorker(runtime, new GitHubLogSource(logs,
                    (repo, remote, run, attempt, sha) -> "error: from the local file"), REPOSITORY_KEY);
            var transactions = new CopyOnWriteArrayList<Integer>();
            github.beforeEach(() -> transactions.add(jdbc.queryForObject("""
                    SELECT count(*) FROM pg_stat_activity
                    WHERE datname=current_database() AND usename='gitci_runtime' AND xact_start IS NOT NULL
                    """, Integer.class)));
            github.failedRun("acme/logs", 8996, "9001", StubGitHub.log("error: build broke " + token + " " + covered.secret()));
            UUID ready = addLogJob(covered.id(), "9001", Instant.now().minusSeconds(86_400));
            assertThat(worker.runOne(Instant.now())).isTrue();
            assertThat(logState(ready)).isEqualTo("READY|false");
            assertThat(jdbc.queryForObject("SELECT raw_log_snippet FROM ci_failures WHERE id=?", String.class, ready))
                    .contains("error: build broke").doesNotContain(token, covered.secret());
            assertThat(github.requests).hasSize(4);
            assertThat(transactions).as("no transaction waits for GitHub").hasSize(4).containsOnly(0);

            github.requests.clear();
            UUID file = addLogJob(local.id(), "9002", Instant.now().minusSeconds(86_400));
            assertThat(worker.runOne(Instant.now())).isTrue();
            assertThat(jdbc.queryForObject("SELECT raw_log_snippet FROM ci_failures WHERE id=?", String.class, file))
                    .isEqualTo("error: from the local file");
            UUID never = addLogJob(gone.id(), "9003", Instant.now().minusSeconds(86_400));
            call(gateway, "DELETE", REPOSITORIES + "/" + gone.id(), OWNER_USER, null, 204, null);
            assertThat(worker.runOne(Instant.now())).isFalse();
            assertThat(logState(never)).isEqualTo("UNAVAILABLE|true");
            assertThat(github.requests).isEmpty();

            github.failedRun("acme/logs-leaving", 8998, "9004", StubGitHub.log("error: too late"));
            UUID stopped = addLogJob(leaving.id(), "9004", Instant.now().minusSeconds(86_400));
            github.beforeEach(() -> {
                if (github.requests.size() == 2) {
                    status("DELETE", REPOSITORIES + "/" + leaving.id(), OWNER_USER);
                }
            });
            assertThat(worker.runOne(Instant.now())).isTrue();
            assertThat(github.requests).as("nothing after the disconnect").hasSize(2);
            assertThat(logState(stopped)).isEqualTo("UNAVAILABLE|true");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM ci_failure_event_outbox WHERE failure_id=?",
                    Integer.class, stopped)).isZero();

            // GitHub refuses the token, so asking again cannot help.
            github.beforeEach(() -> { });
            github.on("/repos/acme/logs/actions/runs/9005/attempts/1", exchange -> exchange.sendResponseHeaders(403, -1));
            UUID denied = addLogJob(covered.id(), "9005", Instant.now().minusSeconds(86_400));
            assertThat(worker.runOne(Instant.now())).isTrue();
            assertThat(jdbc.queryForObject("""
                    SELECT f.log_status || '|' || f.log_error_code || '|' || j.status || '|' || j.attempts
                    FROM ci_failures f JOIN ci_log_fetch_jobs j ON j.failure_id=f.id WHERE f.id=?
                    """, String.class, denied)).isEqualTo("PERMISSION_DENIED|ACTIONS_READ_DENIED|FAILED|1");
            assertThat(worker.runOne(Instant.now().plusSeconds(3600))).isFalse();
        }
    }

    @Test
    void theWaitThatGitHubAsksForBeginsWithItsAnswer() throws Exception {
        var repo = connected("acme/logs-throttle", 9011);
        Path tokens = Files.writeString(temp.resolve("throttle-tokens"), repo.id() + " 9011 " + "canary2".repeat(6));
        try (var github = new StubGitHub(temp); var logs = github.logs(tokens)) {
            var worker = new GitCiLogFetchAndOutboxWorker(runtime, new GitHubLogSource(logs,
                    (id, remote, run, attempt, sha) -> "error: local"), REPOSITORY_KEY);
            var answered = new java.util.concurrent.atomic.AtomicReference<Instant>();
            github.on("/repos/acme/logs-throttle/actions/runs/9201/attempts/1", exchange -> {
                java.util.concurrent.locks.LockSupport.parkNanos(700_000_000L);
                exchange.getResponseHeaders().set("Retry-After", "120");
                answered.set(Instant.now());
                exchange.sendResponseHeaders(429, -1);
            });
            UUID job = addLogJob(repo.id(), "9201", Instant.now().minusSeconds(86_400));
            assertThat(worker.runOne(Instant.now())).isTrue();
            Instant due = jdbc.queryForObject("SELECT next_attempt_at FROM ci_log_fetch_jobs WHERE failure_id=?",
                    java.sql.Timestamp.class, job).toInstant();
            jdbc.update("DELETE FROM ci_log_fetch_jobs WHERE failure_id=?", job);
            assertThat(due).isBetween(answered.get().plusSeconds(120), answered.get().plusSeconds(130));
        }
    }

    @Test
    void countsOnlyRequestsThatGitHubAnsweredAndWaitsAsLongAsTheMonolith() throws Exception {
        var repo = connected("acme/logs-retry", 9010);
        Path tokens = Files.writeString(temp.resolve("retry-tokens"), repo.id() + " 9010 " + "canary2".repeat(6));
        try (var github = new StubGitHub(temp); var logs = github.logs(tokens)) {
            var worker = new GitCiLogFetchAndOutboxWorker(runtime, new GitHubLogSource(logs,
                    (id, remote, run, attempt, sha) -> "error: local"), REPOSITORY_KEY);
            github.on("/repos/acme/logs-retry/actions/runs/9101/attempts/1", exchange -> exchange.sendResponseHeaders(404, -1));
            UUID missing = addLogJob(repo.id(), "9101", Instant.now().minusSeconds(86_400));
            Instant now = Instant.now();
            for (int attempt = 1; attempt <= 3; attempt++) {
                assertThat(worker.runOne(now)).isTrue();
                assertThat(jobState(missing)).isEqualTo(attempt < 3
                        ? "RETRY_WAIT|PENDING|" + attempt + "|" + attempt : "UNAVAILABLE|FAILED|3|3");
                assertThat(worker.runOne(now.plusSeconds(4))).as("too early").isFalse();
                now = now.plusSeconds(400);
            }

            github.on("/repos/acme/logs-retry/actions/runs/9102/attempts/1", exchange -> exchange.sendResponseHeaders(502, -1));
            UUID outage = addLogJob(repo.id(), "9102", Instant.now().minusSeconds(86_400));
            for (int attempt = 0; attempt < 12; attempt++) {
                assertThat(worker.runOne(now)).isTrue();
                now = now.plusSeconds(400);
            }
            // The breaker opened. The attempts without a request were given back.
            assertThat(jdbc.queryForObject("SELECT log_error_code FROM ci_failures WHERE id=?", String.class, outage))
                    .contains("CIRCUIT");
            assertThat(jobState(outage)).startsWith("RETRY_WAIT|PENDING|").endsWith("|0");
            jdbc.update("DELETE FROM ci_log_fetch_jobs WHERE failure_id=?", outage);
        }
    }

    @Test
    void onlyTheSettingLetsGitCiReadFromGitHub() throws Exception {
        GitCiLogFetchAndOutboxWorker.GitCiLogFetcher files = (repo, remote, run, attempt, sha) -> "error: local";
        for (String unset : new String[] {null, "", " "}) {
            var beans = new org.springframework.beans.factory.support.DefaultSingletonBeanRegistry();
            assertThat(GitCiRuntime.logSource(unset, files, beans)).isSameAs(files);
            assertThat(beans.getSingletonCount()).isZero();
        }
        var beans = new org.springframework.beans.factory.support.DefaultSingletonBeanRegistry();
        Path tokens = Files.writeString(temp.resolve("switch-tokens"), UUID.randomUUID() + " 1 " + "canary3".repeat(6));
        assertThat(GitCiRuntime.logSource(tokens.toString(), files, beans)).isInstanceOf(GitHubLogSource.class);
        assertThat(beans.getSingletonNames()).containsExactly("gitHubActionsLogs");
        ((AutoCloseable) beans.getSingleton("gitHubActionsLogs")).close();
        assertThatThrownBy(() -> GitCiRuntime.logSource(temp.resolve("absent").toString(), files, beans))
                .isInstanceOf(Exception.class);
    }

    private static String jobState(UUID failure) {
        return jdbc.queryForObject("""
                SELECT f.log_status || '|' || j.status || '|' || j.attempts || '|' || j.not_found_attempts
                FROM ci_failures f JOIN ci_log_fetch_jobs j ON j.failure_id=f.id WHERE f.id=?
                """, String.class, failure);
    }

    private record Connected(UUID id, String secret, int remoteId) { }

    private static Connected connect(String name) throws Exception {
        var created = JSON.readTree(call(gateway, "POST", REPOSITORIES, OWNER_USER, register(name), 201, null).body());
        return new Connected(UUID.fromString(created.path("repository").path("id").asText()),
                created.path("webhookSecret").asText(), 0);
    }

    private static Connected connected(String name, int remoteId) throws Exception {
        var repo = connect(name);
        jdbc.update("UPDATE repositories SET remote_repo_id=? WHERE id=?", Integer.toString(remoteId), repo.id());
        return new Connected(repo.id(), repo.secret(), remoteId);
    }

    private static void boardKnows(String key, UUID task) {
        when(BOARD_SERVICE.resolveTaskReferences(WORKSPACE, BOARD, List.of(key))).thenReturn(
                Map.of(key, new GitCiScopedReadGateway.ResolvedTaskRef(task, BOARD, WORKSPACE, key, false)));
    }

    private static void assertAccepted(Connected repo, String secret, int number, String reason) throws Exception {
        byte[] push = push(repo.remoteId(), "main", String.format("%040d", number), "Rotation " + number);
        assertThat(deliver(repo.id(), "push", "rotation-" + number, sign(push, secret), push).statusCode())
                .as(reason).isEqualTo(204);
    }

    private static void assertRefused(Connected repo, String secret, int number, String reason) throws Exception {
        byte[] push = push(repo.remoteId(), "main", String.format("%040d", number), "Rotation " + number);
        assertThat(deliver(repo.id(), "push", "rotation-" + number, sign(push, secret), push).statusCode())
                .as(reason).isEqualTo(401);
    }

    private static void assertStored(UUID repository, int receipts, int attempts) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_webhook_receipts WHERE repository_id=?",
                Integer.class, repository)).as("receipts").isEqualTo(receipts);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_webhook_delivery_attempts WHERE repository_id=?",
                Integer.class, repository)).as("attempts").isEqualTo(attempts);
    }

    private static String remoteId(UUID repository) {
        return jdbc.queryForObject("SELECT remote_repo_id FROM repositories WHERE id=?", String.class, repository);
    }

    private static Instant previousValidUntil(UUID repository) {
        var until = jdbc.queryForObject("SELECT previous_secret_valid_until FROM repositories WHERE id=?",
                java.sql.Timestamp.class, repository);
        return until == null ? null : until.toInstant();
    }

    private static JsonNode connection(UUID repository) throws Exception {
        for (var item : JSON.readTree(call(gateway, "GET", REPOSITORIES, OWNER_USER, null, 200, null).body())
                .path("repositories")) {
            if (repository.toString().equals(item.path("id").asText())) return item;
        }
        throw new AssertionError("Repository is not listed");
    }

    private static String test(ServletWebServerApplicationContext server, UUID repository) throws Exception {
        return JSON.readTree(call(server, "POST", REPOSITORIES + "/" + repository + "/test", OWNER_USER, null, 200, null)
                .body()).path("result").asText();
    }

    private static String sign(byte[] body, String secret) {
        return GitHubRawWebhookVerifier.signHmacSha256(body, secret);
    }

    private static byte[] push(int remoteId, String branch, String sha, String message) {
        return """
                {"repository":{"id":%d},"ref":"refs/heads/%s","after":"%s","commits":[{"id":"%s","message":"%s"}]}
                """.formatted(remoteId, branch, sha, sha, message).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] ping(int remoteId, String name) {
        return """
                {"zen":"Keep it simple.","hook_id":77,"repository":{"id":%d,"full_name":"%s"}}
                """.formatted(remoteId, name).getBytes(StandardCharsets.UTF_8);
    }

    private static HttpRequest.Builder webhook(ServletWebServerApplicationContext server, String query, byte[] body) {
        return HttpRequest.newBuilder(URI.create(base(server) + HOOK + query))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
    }

    private static HttpResponse<String> deliver(UUID repository, String event, String delivery, String signature,
            byte[] body) throws IOException, InterruptedException {
        var request = webhook(gateway, "?repositoryId=" + repository, body).header("Content-Type", "application/json")
                .header("X-GitHub-Event", event).header("X-GitHub-Delivery", delivery);
        if (signature != null) request.header("X-Hub-Signature-256", signature);
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static int deliverUnchecked(UUID repository, String event, String delivery, String signature, byte[] body) {
        try {
            return deliver(repository, event, delivery, signature, body).statusCode();
        } catch (IOException | InterruptedException failed) {
            throw new IllegalStateException(failed);
        }
    }

    private static String clusters(UUID workspace, UUID repository) {
        return CLUSTERS + "?workspaceId=" + workspace + "&repositoryId=" + repository;
    }

    private static String cluster(UUID workspace, UUID repository, UUID failure) {
        return """
                {"workspaceId":"%s","repositoryId":"%s","failureId":"%s"}
                """.formatted(workspace, repository, failure);
    }

    private static int clusterJobs(UUID repository) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM ci_failure_cluster_jobs j JOIN ci_failures f ON f.id=j.failure_id
                JOIN ci_pipelines p ON p.id=f.pipeline_id WHERE p.repository_id=?
                """, Integer.class, repository);
    }

    private static String stackTrace(String time, int line) {
        return time + " java.lang.IllegalStateException: payment " + UUID.randomUUID() + " failed\n"
                + "\tat com.acme.Checkout.pay(Checkout.java:" + line + ")\n\tat com.acme.Cart.close(Cart.java:12)";
    }

    private static UUID readyFailure(UUID repository, String run, String log) throws Exception {
        UUID failure = addLogJob(repository, run, Instant.now().minusSeconds(86_400));
        new GitCiLogFetchAndOutboxWorker(runtime, (repo, remote, id, attempt, sha) -> log, REPOSITORY_KEY)
                .runOne(Instant.now());
        assertThat(logState(failure)).isEqualTo("READY|false");
        return failure;
    }

    private static String logState(UUID failure) {
        return jdbc.queryForObject("SELECT log_status || '|' || (raw_log_snippet IS NULL) FROM ci_failures WHERE id=?",
                String.class, failure);
    }

    /** The relay delivered it to Board and gave up on Notification. */
    private static UUID failedEvent(UUID repository, String type) throws Exception {
        relayAll();
        UUID event = event(repository, type, "PENDING", 0);
        jdbc.update("INSERT INTO split_transport_deliveries (event_id, destination, sequence_number)"
                + " VALUES (?, 'notification', 1)", event);
        var broker = mock(RabbitMqSplitBroker.class);
        when(broker.publishMandatory(any())).thenAnswer(call -> "board".equals(
                ((SplitEventEnvelope) call.getArgument(0)).destination())
                ? BrokerPublishStatus.CONFIRMED : BrokerPublishStatus.ACL_DENIED);
        assertThat(new GitCiOutboxRelayWorker(runtime, broker).relayPending(Instant.now(), 10)).isEqualTo(2);
        assertThat(outboxState(event)).isEqualTo("FAILED|CONFIRMED|QUARANTINED");
        return event;
    }

    private static UUID agedEvent(UUID repository, String status, int days) {
        UUID event = event(repository, "git.commit_linked", status, days);
        jdbc.update("UPDATE split_transport_deliveries SET status=?, lease_expires_at=? WHERE event_id=?",
                switch (status) { case "PUBLISHED" -> "CONFIRMED"; case "FAILED" -> "QUARANTINED"; default -> "PENDING"; },
                "PROCESSING".equals(status) ? java.sql.Timestamp.from(Instant.now().plusSeconds(30)) : null, event);
        return event;
    }

    private static UUID event(UUID repository, String type, String status, int days) {
        UUID event = UUID.randomUUID();
        boolean commit = "git.commit_linked".equals(type);
        String number = Integer.toString(1 + Math.floorMod(event.hashCode(), 1_000_000));
        jdbc.update("""
                INSERT INTO git_domain_event_outbox (id, repository_id, task_id, event_type, git_object_key, repo, pr_url,
                        author, occurred_at, workspace_id, status, created_at, published_at, claim_token, lease_until)
                SELECT ?, ?, ?, ?, ?, 'acme/events', ?, ?, now(), ?, s, now() - make_interval(days => ?),
                    CASE WHEN s='PUBLISHED' THEN now() - make_interval(days => ?) END,
                    CASE WHEN s='PROCESSING' THEN gen_random_uuid() END,
                    CASE WHEN s='PROCESSING' THEN now() + interval '1 hour' END
                FROM (SELECT CAST(? AS varchar) AS s) wanted
                """, event, repository, UUID.randomUUID(), type,
                commit ? (event.toString() + event).replace("-", "").substring(0, 40) : number,
                commit ? null : "https://github.com/acme/events/pull/" + number, commit ? "canary-author" : null,
                WORKSPACE, days, days, status);
        jdbc.update("INSERT INTO split_transport_deliveries (event_id, destination, sequence_number) VALUES (?, 'board', 1)",
                event);
        return event;
    }

    private static UUID foreignRepository() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO repositories (id, workspace_id, provider, remote_repo_id, name, repository_url, webhook_secret_ref)
                VALUES (?, ?, 'GITHUB', ?, 'other/hidden', 'https://github.com/other/hidden', 'test:hidden')
                """, id, FOREIGN_WORKSPACE, Integer.toString(1 + Math.floorMod(id.hashCode(), 1_000_000)));
        return id;
    }

    private static String outboxState(UUID event) {
        return jdbc.queryForObject("""
                SELECT o.status || '|' || (SELECT string_agg(d.status, '|' ORDER BY d.destination)
                    FROM split_transport_deliveries d WHERE d.event_id=o.id)
                FROM git_domain_event_outbox o WHERE o.id=?
                """, String.class, event);
    }

    private static String stored(UUID event) {
        return jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM git_domain_event_outbox WHERE id=?) || '|'
                    || (SELECT count(*) FROM split_transport_deliveries WHERE event_id=?)
                """, String.class, event, event);
    }

    private static RabbitMqSplitBroker relayAll() throws Exception {
        var broker = mock(RabbitMqSplitBroker.class);
        when(broker.publishMandatory(any())).thenReturn(BrokerPublishStatus.CONFIRMED);
        new GitCiOutboxRelayWorker(runtime, broker).relayPending(Instant.now().plusSeconds(3600), 100);
        return broker;
    }

    private static int status(String method, String path, UUID actor) {
        try {
            var request = HttpRequest.newBuilder(URI.create(base(gateway) + path)).header("Authorization", "Bearer " + actor)
                    .method(method, HttpRequest.BodyPublishers.noBody()).build();
            return HTTP.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (IOException | InterruptedException failed) {
            throw new IllegalStateException(failed);
        }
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
