package io.devflow.split.gitci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.contract.transport.BrokerPublishStatus;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.OperatorReplayCommand;
import io.devflow.split.transport.RabbitMqSplitBroker;
import io.devflow.split.transport.RemovedTasks;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

/** What GitCI does when Board deleted a task, also while a webhook that still names the task is on its way. */
class GitCiTaskRemovalIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant BASE = Instant.parse("2026-12-28T10:00:00Z");
    private static final String SECRET = "whsec_gitci_task_removal_test_12345";
    private static final String SHA = "a".repeat(40);
    private static final String OTHER_SHA = "b".repeat(40);
    private static final byte[] KEY = new byte[32];
    private static final AtomicLong REMOTE_IDS = new AtomicLong(91_000);
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("devflow_gitci");
    private static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3.13-management-alpine");
    private static JdbcTemplate jdbc;

    @TempDir Path files;
    private final long remoteId = REMOTE_IDS.incrementAndGet();
    private final UUID workspace = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final UUID doomed = UUID.randomUUID();
    private final UUID kept = UUID.randomUUID();
    private UUID repository;
    private SplitGitHubWebhookService webhooks;
    private GitCiTaskRemovalConsumer consumer;
    private int deliveries;

    @BeforeAll
    static void start() {
        POSTGRES.start();
        RABBIT.start();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()));
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        Flyway.configure().dataSource(jdbc.getDataSource())
                .locations("filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath())
                .schemas("history").defaultSchema("public").load().migrate();
        // Each side stops after its last write and before its commit while a test holds the lock.
        jdbc.execute("""
                CREATE FUNCTION pause_before_commit() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    PERFORM pg_advisory_xact_lock_shared(8502);
                    RETURN NEW;
                END $$;
                CREATE TRIGGER pause_webhook BEFORE UPDATE ON github_webhook_receipts
                FOR EACH ROW WHEN (NEW.delivery_id = 'paused' AND NEW.status = 'COMPLETED')
                EXECUTE FUNCTION pause_before_commit();
                CREATE TRIGGER pause_cleanup BEFORE UPDATE ON split_transport_cursors
                FOR EACH ROW EXECUTE FUNCTION pause_before_commit();
                """);
    }

    @AfterAll
    static void stop() {
        RABBIT.stop();
        POSTGRES.stop();
    }

    @BeforeEach
    void bind() throws Exception {
        jdbc.execute("TRUNCATE repositories, split_transport_deliveries, split_transport_sequences,"
                + " split_transport_quarantine, split_transport_receipts, split_transport_cursors,"
                + " split_transport_parked, split_transport_consumer_retries, split_transport_replay_audit,"
                + " split_ci_task_failed_intents, split_removed_tasks, split_erased_workspaces,"
                + " split_fixture_idempotency CASCADE");
        repository = bind(remoteId, "devflow/removal");
        webhooks = new SplitGitHubWebhookService(jdbc.getDataSource(),
                new GitHubRawWebhookVerifier(jdbc.getDataSource(), KEY), new StaleReferences(), (changed, tasks) -> {});
        consumer = new GitCiTaskRemovalConsumer(new JdbcSplitTransportStore(jdbc.getDataSource(), null));
    }

    private UUID bind(long remote, String name) throws Exception {
        return bind(workspace, remote, name);
    }

    private UUID bind(UUID workspace, long remote, String name) throws Exception {
        return new GitCiOfflineBindingCommand(jdbc.getDataSource()).execute(
                new FixtureRunRequest(FixtureEnvironment.STAGING_ISOLATED, "staging.local", Set.of("staging.local"),
                        "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "ops-test", null),
                workspace, board, Long.toString(remote), name, "https://github.com/" + name, SECRET, KEY).repositoryId();
    }

    @Test
    void theLinksOfTheTaskGoAndEverythingElseStays() throws Exception {
        linkBothTasks();
        accept("push", push("T-001 only", OTHER_SHA));
        assertThat(links(doomed)).containsExactly(2L, 1L, 1L);
        assertThat(links(kept)).containsExactly(1L, 1L, 1L);
        assertThat(mirror("git_commits", "sha", OTHER_SHA)).isEqualTo(doomed);
        var untouched = rowsWithoutLinks();
        var removal = removal(1, doomed);

        assertThat(consumer.consume(removal, BASE)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);

        assertThat(links(doomed)).containsExactly(0L, 0L, 0L);
        assertThat(links(kept)).containsExactly(1L, 1L, 1L);
        // The remaining task is now the only one, so the single-task mirrors name it.
        assertThat(mirror("git_commits", "sha", SHA)).isEqualTo(kept);
        assertThat(mirror("git_commits", "sha", OTHER_SHA)).isNull();
        assertThat(mirror("pull_requests", "head_sha", SHA)).isEqualTo(kept);
        assertThat(rowsWithoutLinks()).isEqualTo(untouched);
        assertThat(jdbc.queryForMap("SELECT task_id, workspace_id FROM split_removed_tasks"))
                .isEqualTo(Map.of("task_id", doomed, "workspace_id", workspace));

        var after = everything();
        assertThat(consumer.consume(removal, BASE)).isEqualTo(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
        assertThat(everything()).isEqualTo(after);
    }

    @Test
    void aBatchOfABoardRemovesEveryTaskInIt() throws Exception {
        linkBothTasks();
        var ids = new java.util.ArrayList<>(List.of(doomed, kept));
        while (ids.size() < RemovedTasks.MAX_BATCH) ids.add(UUID.randomUUID());

        assertThat(consumer.consume(removal(board, 1, ids), BASE)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);

        assertThat(links(doomed)).containsExactly(0L, 0L, 0L);
        assertThat(links(kept)).containsExactly(0L, 0L, 0L);
        assertThat(mirror("git_commits", "sha", SHA)).isNull();
        assertThat(count("split_removed_tasks")).isEqualTo(100);
        assertThat(count("git_commits")).isEqualTo(1);
    }

    @Test
    void aRemovalWaitsInTheQueueWhileGitCiIsDownAndSurvivesACrashBeforeTheAck() throws Exception {
        linkBothTasks();
        try (var broker = broker()) {
            broker.declareAndBindDestinationQueue("gitci");
            assertThat(broker.publishMandatory(removal(1, doomed))).isEqualTo(BrokerPublishStatus.CONFIRMED);
        }
        assertThat(links(doomed)).containsExactly(1L, 1L, 1L);
        try (var broker = broker()) {
            broker.consumeOne("gitci", event -> {
                consume(event);
                return ConsumerDeliveryOutcome.CRASHED_BEFORE_ACK;
            });
        }
        var after = everything();
        assertThat(links(doomed)).containsExactly(0L, 0L, 0L);
        try (var broker = broker()) {
            broker.declareAndBindDestinationQueue("gitci");
            assertThat(broker.consumeOne("gitci", this::consume)).isEqualTo(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
            assertThat(broker.consumeOne("gitci", this::consume)).isNull();
        }
        assertThat(everything()).isEqualTo(after);
    }

    @Test
    void unsentGitEventsOfTheTaskStillLeaveAndHoldUpNothing() throws Exception {
        linkBothTasks();
        long pending = pendingDeliveries();
        assertThat(pending).isPositive();
        assertThat(consumer.consume(removal(1, doomed), BASE)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(pendingDeliveries()).isEqualTo(pending);

        try (var broker = broker()) {
            for (String queue : List.of("board", "notification", "ai")) broker.declareAndBindDestinationQueue(queue);
            assertThat(new GitCiOutboxRelayWorker(jdbc.getDataSource(), broker).relayPending(Instant.now(), 100))
                    .isEqualTo((int) pending);
        }
        assertThat(pendingDeliveries()).isZero();
        assertThat(jdbc.queryForList("SELECT DISTINCT status FROM git_domain_event_outbox", String.class))
                .containsExactly("PUBLISHED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"push", "pull_request", "workflow_run"})
    void aLaterWebhookThatStillNamesTheTaskLinksOnlyTheOthers(String type) throws Exception {
        if ("workflow_run".equals(type)) accept("push", push("T-001 T-002 work", SHA));
        assertThat(consumer.consume(removal(1, doomed), BASE)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        long events = eventsOf(doomed);

        accept(type, webhook(type));

        assertOnlyTheOtherTaskIsLinked(type);
        assertThat(eventsOf(doomed)).isEqualTo(events);
    }

    /** Board resolved both tasks for the webhook before the deletion. Whoever comes first, no link stays. */
    @ParameterizedTest
    @CsvSource({"push,true", "push,false", "pull_request,true", "pull_request,false", "workflow_run,true",
            "workflow_run,false"})
    void aWebhookThatOverlapsTheCleanupLeavesNoLink(String type, boolean webhookFirst) throws Exception {
        if ("workflow_run".equals(type)) accept("push", push("T-001 T-002 work", SHA));
        long events = eventsOf(doomed);
        CompletableFuture<SplitGitHubWebhookService.WebhookOutcome> webhook;
        CompletableFuture<ConsumerDeliveryOutcome> cleanup;
        try (var gate = jdbc.getDataSource().getConnection(); var statement = gate.createStatement()) {
            statement.execute("SELECT pg_advisory_lock(8502)");
            if (webhookFirst) {
                webhook = CompletableFuture.supplyAsync(() -> send("paused", type, webhook(type)));
                awaitWaiting(1);
                cleanup = CompletableFuture.supplyAsync(() -> consume(removal(1, doomed)));
            } else {
                cleanup = CompletableFuture.supplyAsync(() -> consume(removal(1, doomed)));
                awaitWaiting(1);
                webhook = CompletableFuture.supplyAsync(() -> send("late", type, webhook(type)));
            }
            awaitWaiting(2);
            statement.execute("SELECT pg_advisory_unlock(8502)");
        }
        assertThat(webhook.get(10, TimeUnit.SECONDS).httpStatus()).isEqualTo(204);
        assertThat(cleanup.get(10, TimeUnit.SECONDS)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);

        assertOnlyTheOtherTaskIsLinked(type);
        if (!webhookFirst) assertThat(eventsOf(doomed)).isEqualTo(events);
        assertThat(count("split_transport_consumer_retries")).isZero();
    }

    /** Two cleanups of the same commit must not leave the mirror on a task that the other one removed. */
    @Test
    void overlappingCleanupsOfOneCommitLeaveNoMirror() throws Exception {
        linkBothTasks();
        CompletableFuture<ConsumerDeliveryOutcome> first;
        CompletableFuture<ConsumerDeliveryOutcome> second;
        try (var gate = jdbc.getDataSource().getConnection(); var statement = gate.createStatement()) {
            statement.execute("SELECT pg_advisory_lock(8502)");
            first = CompletableFuture.supplyAsync(() -> consume(removal(1, doomed)));
            awaitWaiting(1);
            second = CompletableFuture.supplyAsync(() -> consume(removal(kept, 1, List.of(kept))));
            awaitWaiting(2);
            statement.execute("SELECT pg_advisory_unlock(8502)");
        }
        assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(mirror("git_commits", "sha", SHA)).isNull();
        assertThat(mirror("pull_requests", "head_sha", SHA)).isNull();
    }

    /**
     * Batch 2 of a deleted board arrived first and is applied in the transaction of batch 1. A push that names a card
     * of each must wait at one place only, otherwise PostgreSQL aborts it and GitHub does not send it again.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aPushDuringTheDrainOfParkedBatchesOnlyWaits(boolean storedCommit) throws Exception {
        if (storedCommit) accept("push", push("T-001 T-002 first", SHA));
        var first = new java.util.ArrayList<>(List.of(doomed));
        // Enough cards for some of the first batch to come after the second one in any order of locks.
        for (int i = 1; i < RemovedTasks.MAX_BATCH; i++) first.add(UUID.randomUUID());
        assertThat(consume(removal(board, 2, List.of(kept)))).isEqualTo(ConsumerDeliveryOutcome.GAP_PARKED);

        CompletableFuture<ConsumerDeliveryOutcome> cleanup;
        CompletableFuture<SplitGitHubWebhookService.WebhookOutcome> webhook;
        try (var gate = jdbc.getDataSource().getConnection(); var statement = gate.createStatement()) {
            statement.execute("SELECT pg_advisory_lock(8502)");
            // The first batch is applied and stops before the second.
            cleanup = CompletableFuture.supplyAsync(() -> consume(removal(board, 1, first)));
            awaitWaiting(1);
            webhook = CompletableFuture.supplyAsync(() -> send("late", "push", push("T-001 T-002 again", SHA)));
            awaitWaiting(2);
            statement.execute("SELECT pg_advisory_unlock(8502)");
        }
        assertThat(cleanup.get(10, TimeUnit.SECONDS)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(webhook.get(10, TimeUnit.SECONDS).httpStatus()).isEqualTo(204);
        for (UUID task : List.of(doomed, kept)) assertThat(links(task)).containsExactly(0L, 0L, 0L);
        assertThat(count("git_commits")).isOne();
        assertThat(count("split_removed_tasks")).isEqualTo(RemovedTasks.MAX_BATCH + 1);
    }

    /** A merge after the deletion sends stored commits again and names no card, but it locks the same commit rows. */
    @Test
    void aPushThatNamesNoCardAlsoWaitsForTheDrain() throws Exception {
        // The push locks commits in ID order. The cleanup reaches the second one first.
        for (var commit : List.of(new Object[] {new UUID(0, 2), SHA}, new Object[] {new UUID(0, 1), OTHER_SHA})) {
            jdbc.update("INSERT INTO git_commits(id, repository_id, sha, message, committed_at)"
                    + " VALUES (?, ?, ?, 'work', now())", commit[0], repository, commit[1]);
        }
        accept("push", push("T-001 first", SHA));
        accept("push", push("T-002 second", OTHER_SHA));
        assertThat(consume(removal(board, 2, List.of(kept)))).isEqualTo(ConsumerDeliveryOutcome.GAP_PARKED);

        CompletableFuture<ConsumerDeliveryOutcome> cleanup;
        CompletableFuture<SplitGitHubWebhookService.WebhookOutcome> webhook;
        try (var gate = jdbc.getDataSource().getConnection(); var statement = gate.createStatement()) {
            statement.execute("SELECT pg_advisory_lock(8502)");
            cleanup = CompletableFuture.supplyAsync(() -> consume(removal(board, 1, List.of(doomed))));
            awaitWaiting(1);
            webhook = CompletableFuture.supplyAsync(() -> send("merge", "push", Map.of(
                    "repository", Map.of("id", remoteId), "ref", "refs/heads/main", "commits", Stream.of(SHA, OTHER_SHA)
                            .map(sha -> Map.of("id", sha, "message", "merge", "timestamp", BASE.toString())).toList())));
            awaitWaiting(2);
            statement.execute("SELECT pg_advisory_unlock(8502)");
        }
        assertThat(cleanup.get(10, TimeUnit.SECONDS)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(webhook.get(10, TimeUnit.SECONDS).httpStatus()).isEqualTo(204);
        for (UUID task : List.of(doomed, kept)) assertThat(links(task)).containsExactly(0L, 0L, 0L);
        assertThat(count("git_commits")).isEqualTo(2);
    }

    /** Both write one row per card for the event order, so they must lock the cards in the same order. */
    @Test
    void twoRepositoriesThatNameTheSameCardsInOppositeOrderDoNotBlockEachOther() throws Exception {
        long otherRemote = REMOTE_IDS.incrementAndGet();
        UUID other = bind(otherRemote, "devflow/removal-two");
        for (int round = 0; round < 25; round++) {
            String sha = "%040x".formatted(round + 1);
            int number = round;
            var one = CompletableFuture.supplyAsync(() -> send(repository, "one-" + number, "push",
                    commits(remoteId, sha, "T-001", "T-002")));
            var two = CompletableFuture.supplyAsync(() -> send(other, "two-" + number, "push",
                    commits(otherRemote, sha, "T-002", "T-001")));
            assertThat(one.get(10, TimeUnit.SECONDS).httpStatus()).isEqualTo(204);
            assertThat(two.get(10, TimeUnit.SECONDS).httpStatus()).isEqualTo(204);
        }
        assertThat(links(doomed)).containsExactly(50L, 0L, 0L);
        assertThat(links(kept)).containsExactly(50L, 0L, 0L);
    }

    /** One push whose commits name one card each, in the given order. */
    private static Map<String, Object> commits(long remote, String sha, String... keys) {
        var commits = new java.util.ArrayList<Map<String, Object>>();
        for (String key : keys) {
            commits.add(Map.of("id", (commits.isEmpty() ? "a" : "b") + sha.substring(1), "message", key + " work",
                    "timestamp", BASE.toString()));
        }
        return Map.of("repository", Map.of("id", remote), "ref", "refs/heads/main", "commits", commits);
    }

    /** A cleanup may hold up the webhooks of its own workspace only, and not for long. */
    @Test
    void theDrainOfALargeBoardFitsTheWaitOfAWebhook() throws Exception {
        accept("push", push("T-002 stays", OTHER_SHA));
        var cards = Stream.generate(UUID::randomUUID).limit(2_000).toList();
        jdbc.update("""
                INSERT INTO git_commits(repository_id, sha, message, committed_at)
                SELECT ?, lpad(to_hex(i), 40, '0'), 'work', now() FROM generate_series(1, 20000) i
                """, repository);
        jdbc.update("""
                INSERT INTO git_commit_task_links(commit_id, task_id, source_kind)
                SELECT c.id, card.id, 'MESSAGE' FROM unnest(?::uuid[]) WITH ORDINALITY card(id, n)
                JOIN git_commits c ON c.sha = lpad(to_hex(card.n), 40, '0')
                """, (Object) cards.stream().map(UUID::toString).toArray(String[]::new));
        jdbc.execute("ANALYZE git_commits, git_commit_task_links");
        int batches = cards.size() / RemovedTasks.MAX_BATCH;
        for (int batch = 2; batch <= batches; batch++) {
            assertThat(consume(removal(board, batch, batchOf(cards, batch)))).isEqualTo(ConsumerDeliveryOutcome.GAP_PARKED);
        }
        CompletableFuture<ConsumerDeliveryOutcome> cleanup;
        CompletableFuture<SplitGitHubWebhookService.WebhookOutcome> webhook;
        long started;
        try (var gate = jdbc.getDataSource().getConnection(); var statement = gate.createStatement()) {
            statement.execute("SELECT pg_advisory_lock(8502)");
            cleanup = CompletableFuture.supplyAsync(() -> consume(removal(board, 1, batchOf(cards, 1))));
            awaitWaiting(1);
            webhook = CompletableFuture.supplyAsync(() -> send("late", "push", push("T-002 again", SHA)));
            awaitWaiting(2);
            // Another workspace does not notice.
            try (var elsewhere = jdbc.getDataSource().getConnection(); var timeout = elsewhere.createStatement()) {
                elsewhere.setAutoCommit(false);
                timeout.execute("SET LOCAL lock_timeout = '1ms'");
                assertThat(RemovedTasks.lock(elsewhere, UUID.randomUUID(), List.of(kept))).isEmpty();
                elsewhere.rollback();
            }
            started = System.nanoTime();
            statement.execute("SELECT pg_advisory_unlock(8502)");
        }
        assertThat(cleanup.get(10, TimeUnit.SECONDS)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        System.out.println("Drained " + batches + " batches in "
                + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) + " ms");
        assertThat(webhook.get(10, TimeUnit.SECONDS).httpStatus()).isEqualTo(204);
        assertThat(links(kept)).containsExactly(2L, 0L, 0L);
        assertThat(count("git_commit_task_links")).isEqualTo(2);
        assertThat(count("split_removed_tasks")).isEqualTo(cards.size());
    }

    private static List<UUID> batchOf(List<UUID> cards, int batch) {
        return cards.subList((batch - 1) * RemovedTasks.MAX_BATCH, batch * RemovedTasks.MAX_BATCH);
    }

    @Test
    void anUnreadableOrForgedRemovalIsQuarantinedAndTouchesNothing() throws Exception {
        linkBothTasks();
        var before = links(doomed);
        String id = "\"" + doomed + "\"";
        String tooMany = String.join(",", Stream.generate(() -> "\"" + UUID.randomUUID() + "\"").limit(101).toList());
        for (String payload : List.of("{}", "[]", "{\"taskIds\":[]}", "{\"taskIds\":" + id + "}",
                "{\"taskIds\":[" + id + "," + id + "]}", "{\"taskIds\":[" + id + "],\"title\":\"x\"}",
                "{\"taskIds\":[\"1-1-1-1-1\"]}", "{\"taskIds\":[null]}", "{\"taskIds\":[" + tooMany + "]}")) {
            assertThat(consumer.consume(event("board", doomed, 1, payload), BASE)).as(payload)
                    .isEqualTo(ConsumerDeliveryOutcome.QUARANTINED);
        }
        assertThat(jdbc.queryForList("SELECT DISTINCT reason FROM split_transport_quarantine", String.class))
                .containsExactly("INVALID_TASK_REMOVAL");
        assertThat(consumer.consume(event("ai", doomed, 1, "{\"taskIds\":[" + id + "]}"), BASE))
                .isEqualTo(ConsumerDeliveryOutcome.QUARANTINED);
        assertThat(links(doomed)).isEqualTo(before);
        assertThat(count("split_removed_tasks")).isZero();
        assertThat(count("split_transport_receipts")).isZero();
    }

    @Test
    void theOperatorReplaysAQuarantinedRemoval() throws Exception {
        linkBothTasks();
        var removal = removal(1, doomed);
        new JdbcSplitTransportStore(jdbc.getDataSource(), null)
                .quarantine("gitci", removal, "TRANSIENT_RETRIES_EXHAUSTED", 5, BASE);
        String token = Files.writeString(files.resolve("token"), "operator-token").toString();

        assertThat(OperatorReplayCommand.run("gitci", jdbc.getDataSource(), Path.of(token), new String[] {"replay",
                "--event-id", removal.eventId().toString(), "--operator", "tester", "--reason", "database is back",
                "--token-file", token}, store -> new GitCiTaskRemovalConsumer(store)::consume)).isZero();

        assertThat(links(doomed)).containsExactly(0L, 0L, 0L);
        assertThat(links(kept)).containsExactly(1L, 1L, 1L);
    }

    /** What was never sent goes with the workspace, and the relay goes on with the events of the others. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theRelayGoesOnAfterAnErasureThatOvertakesIt(boolean claimed) throws Exception {
        linkBothTasks();
        long remote = REMOTE_IDS.incrementAndGet();
        UUID others = UUID.randomUUID();
        UUID other = bind(others, remote, "devflow/other");
        assertThat(send(other, "other", "push", commits(remote, SHA, "T-001")).httpStatus()).isEqualTo(204);
        if (claimed) {
            // The relay holds a lease on every event while the broker is slow.
            jdbc.update("UPDATE split_transport_deliveries SET lease_owner='relay', attempt_count=1,"
                    + " lease_expires_at=now() + interval '30 seconds'");
        }
        long mine = jdbc.queryForObject("SELECT count(*) FROM split_transport_deliveries WHERE event_id IN"
                + " (SELECT id FROM git_domain_event_outbox WHERE workspace_id=?)", Long.class, others);
        assertThat(pendingDeliveries()).isGreaterThan(mine);

        GitCiWorkspaceErasure.erase(jdbc.getDataSource(), workspace);

        assertThat(jdbc.queryForList("SELECT id FROM repositories", UUID.class)).containsExactly(other);
        assertThat(pendingDeliveries()).isEqualTo(mine);
        try (var broker = broker()) {
            for (String queue : List.of("board", "notification", "ai")) broker.declareAndBindDestinationQueue(queue);
            assertThat(new GitCiOutboxRelayWorker(jdbc.getDataSource(), broker)
                    .relayPending(Instant.now().plusSeconds(60), 100)).isEqualTo((int) mine);
        }
        assertThat(jdbc.queryForList("SELECT DISTINCT status FROM split_transport_deliveries", String.class))
                .containsExactly("CONFIRMED");
        assertThat(count("split_transport_quarantine")).isZero();
    }

    @ParameterizedTest
    @CsvSource({"push,true", "push,false", "pull_request,true", "pull_request,false", "workflow_run,true",
            "workflow_run,false"})
    void aWebhookThatOverlapsAnErasureLeavesNoRow(String type, boolean webhookFirst) throws Exception {
        accept("push", push("T-001 earlier", "workflow_run".equals(type) ? SHA : OTHER_SHA));
        CompletableFuture<Void> erasure;
        CompletableFuture<SplitGitHubWebhookService.WebhookOutcome> webhook;
        try (var gate = jdbc.getDataSource().getConnection(); var statement = gate.createStatement()) {
            if (webhookFirst) {
                statement.execute("SELECT pg_advisory_lock(8502)");
                webhook = CompletableFuture.supplyAsync(() -> send("paused", type, webhook(type)));
                awaitWaiting(1);
                erasure = CompletableFuture.runAsync(this::eraseWorkspace);
            } else {
                // Holds the erasure right before its first statement about the repository.
                gate.setAutoCommit(false);
                statement.execute("LOCK TABLE split_transport_deliveries IN SHARE MODE");
                erasure = CompletableFuture.runAsync(this::eraseWorkspace);
                awaitWaiting(1);
                webhook = CompletableFuture.supplyAsync(() -> send("late", type, webhook(type)));
            }
            awaitWaiting(2);
            if (webhookFirst) statement.execute("SELECT pg_advisory_unlock(8502)");
            else gate.commit();
        }
        erasure.get(10, TimeUnit.SECONDS);
        assertThat(webhook.get(10, TimeUnit.SECONDS).httpStatus()).isEqualTo(webhookFirst ? 204 : 401);

        assertThat(everything().entrySet().stream().filter(table -> table.getValue().stream()
                .anyMatch(row -> row.contains(workspace.toString()) || row.contains(repository.toString())))
                .map(Map.Entry::getKey)).containsOnly("split_erased_workspaces", "split_fixture_idempotency");
        assertThat(count("split_transport_deliveries")).isZero();
    }

    /** The marker is there first and a large repository goes some time later. Whatever still arrives names no card. */
    @ParameterizedTest
    @ValueSource(strings = {"push", "pull_request", "workflow_run"})
    void aWebhookOfAnErasedWorkspaceNamesNoTask(String type) throws Exception {
        if ("workflow_run".equals(type)) accept("push", push("T-001 T-002 work", SHA));
        var links = List.of(links(doomed), links(kept));
        long events = eventsOf(doomed) + eventsOf(kept);
        jdbc.update("INSERT INTO split_erased_workspaces (workspace_id) VALUES (?)", workspace);

        accept(type, webhook(type));

        assertThat(List.of(links(doomed), links(kept))).isEqualTo(links);
        assertThat(eventsOf(doomed) + eventsOf(kept)).isEqualTo(events);
    }

    /** One statement for a whole repository can need more than the time it has, and then nothing is ever deleted. */
    @Test
    void anErasureThatStopsLateHasDeletedTheBatchesBefore() throws Exception {
        long remote = REMOTE_IDS.incrementAndGet();
        UUID other = bind(UUID.randomUUID(), remote, "devflow/other");
        int commits = GitCiWorkspaceErasure.COMMITS + 1;
        int runs = GitCiWorkspaceErasure.PIPELINES + 1;
        for (UUID owner : List.of(repository, other)) {
            jdbc.update("""
                    INSERT INTO git_commits (repository_id, sha, message, committed_at)
                    SELECT ?, md5(n::text) || '00000000', 'work', now() FROM generate_series(1, ?) n
                    """, owner, commits);
            jdbc.update("""
                    WITH run AS (
                        INSERT INTO ci_pipelines (repository_id, pipeline_id, commit_sha, status)
                        SELECT ?, n::text, md5(n::text) || '00000000', 'FAILED' FROM generate_series(1, ?) n
                        RETURNING id, pipeline_id, commit_sha),
                    failure AS (
                        INSERT INTO ci_failures (pipeline_id, failure_key, stage_name, job_name)
                        SELECT id, 'run', 'test', 'test' FROM run RETURNING id, pipeline_id),
                    event AS (
                        INSERT INTO ci_failure_event_outbox (pipeline_id, failure_id, repository_id, workspace_id,
                            provider_run_id, run_attempt, repo, commit_sha, occurred_at)
                        SELECT f.pipeline_id, f.id, r.id, r.workspace_id, run.pipeline_id, 1, r.name, run.commit_sha, now()
                        FROM failure f JOIN run ON run.id = f.pipeline_id JOIN repositories r ON r.id = ?
                        RETURNING id)
                    INSERT INTO split_transport_deliveries (event_id, destination, sequence_number)
                    SELECT id, 'ai', 1 FROM event
                    """, owner, runs, owner);
        }
        jdbc.execute("""
                CREATE FUNCTION refuse() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'out of time'; END $$;
                CREATE TRIGGER refuse BEFORE DELETE ON repositories FOR EACH ROW EXECUTE FUNCTION refuse()
                """);
        try {
            assertThatThrownBy(() -> GitCiWorkspaceErasure.erase(jdbc.getDataSource(), workspace))
                    .hasMessageContaining("out of time");
        } finally {
            jdbc.execute("DROP TRIGGER refuse ON repositories; DROP FUNCTION refuse()");
        }
        assertThat(count("repositories")).isEqualTo(2);
        assertThat(count("git_commits")).isEqualTo(commits);
        for (String table : List.of("ci_pipelines", "ci_failures", "ci_failure_event_outbox",
                "split_transport_deliveries")) {
            assertThat(count(table)).as(table).isEqualTo(runs);
        }

        GitCiWorkspaceErasure.erase(jdbc.getDataSource(), workspace);

        assertThat(jdbc.queryForList("SELECT id FROM repositories", UUID.class)).containsExactly(other);
        assertThat(jdbc.queryForList("SELECT DISTINCT repository_id FROM git_commits", UUID.class)).containsExactly(other);
        assertThat(count("split_transport_deliveries")).isEqualTo(runs);
    }

    private void eraseWorkspace() {
        try {
            GitCiWorkspaceErasure.erase(jdbc.getDataSource(), workspace);
        } catch (java.sql.SQLException failed) {
            throw new IllegalStateException(failed);
        }
    }

    private void linkBothTasks() throws Exception {
        accept("push", push("T-001 T-002 work", SHA));
        accept("pull_request", webhook("pull_request"));
        accept("workflow_run", webhook("workflow_run"));
    }

    private void assertOnlyTheOtherTaskIsLinked(String type) {
        assertThat(links(doomed)).containsExactly(0L, 0L, 0L);
        assertThat(links(kept)).containsExactly("pull_request".equals(type) ? 0L : 1L,
                "pull_request".equals(type) ? 1L : 0L, "workflow_run".equals(type) ? 1L : 0L);
        String parent = "pull_request".equals(type) ? "pull_requests" : "git_commits";
        assertThat(jdbc.queryForList("SELECT task_id FROM " + parent, UUID.class)).containsExactly(kept);
    }

    /** Links to commits, to pull requests and to failed runs. */
    private static List<Long> links(UUID task) {
        return Stream.of("git_commit_task_links", "git_pull_request_task_links", "ci_failed_task_links")
                .map(table -> jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE task_id=?", Long.class, task))
                .toList();
    }

    private static UUID mirror(String table, String key, String value) {
        return jdbc.queryForObject("SELECT task_id FROM " + table + " WHERE " + key + "=?", UUID.class, value);
    }

    /** Git events and failed-run events that were created for the task. */
    private static long eventsOf(UUID task) {
        return jdbc.queryForObject("SELECT (SELECT count(*) FROM git_domain_event_outbox WHERE task_id=?)"
                + " + (SELECT count(*) FROM split_ci_task_failed_intents WHERE task_id=?)", Long.class, task, task);
    }

    private static long pendingDeliveries() {
        return jdbc.queryForObject("SELECT count(*) FROM split_transport_deliveries WHERE status='PENDING'", Long.class);
    }

    private static long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    /** Every table but the links, the transport state and the tombstones, with the mirrors left out. */
    private static Map<String, List<String>> rowsWithoutLinks() {
        var rows = everything();
        rows.keySet().removeIf(table -> table.endsWith("_task_links") || List.of("split_transport_receipts",
                "split_transport_cursors", "split_removed_tasks").contains(table));
        rows.replaceAll((table, lines) -> List.of("git_commits", "pull_requests").contains(table)
                ? jdbc.queryForList("SELECT (to_jsonb(t) - 'task_id')::text FROM " + table + " t ORDER BY 1", String.class)
                : lines);
        return rows;
    }

    private static Map<String, List<String>> everything() {
        var rows = new TreeMap<String, List<String>>();
        for (String table : jdbc.queryForList("SELECT tablename FROM pg_tables WHERE schemaname='public'", String.class)) {
            rows.put(table, jdbc.queryForList("SELECT t::text FROM " + table + " t ORDER BY 1", String.class));
        }
        return rows;
    }

    private static void awaitWaiting(int expected) throws Exception {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500);
        int waiting = 0;
        while (waiting < expected && System.nanoTime() < end) {
            waiting = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock'"
                    + " AND datname=current_database()", Integer.class);
            Thread.sleep(5);
        }
        assertThat(waiting).as("transactions that wait").isEqualTo(expected);
    }

    private SplitEventEnvelope removal(long sequence, UUID task) {
        return removal(task, sequence, List.of(task));
    }

    private SplitEventEnvelope removal(UUID aggregate, long sequence, Collection<UUID> tasks) {
        return event("board", aggregate, sequence, RemovedTasks.toJson(tasks));
    }

    private SplitEventEnvelope event(String producer, UUID aggregate, long sequence, String payload) {
        return new SplitEventEnvelope(UUID.randomUUID(), RemovedTasks.EVENT, 1, BASE, UUID.randomUUID(),
                UUID.randomUUID(), workspace, aggregate, producer, "gitci", sequence, payload);
    }

    private ConsumerDeliveryOutcome consume(SplitEventEnvelope event) {
        try {
            return consumer.consume(event, BASE);
        } catch (java.sql.SQLException failed) {
            throw new IllegalStateException(failed);
        }
    }

    private static RabbitMqSplitBroker broker() throws Exception {
        return new RabbitMqSplitBroker(RABBIT.getHost(), RABBIT.getAmqpPort(), RABBIT.getAdminUsername(),
                RABBIT.getAdminPassword(), 5000);
    }

    private void accept(String type, Map<String, Object> body) {
        var outcome = send("delivery-" + ++deliveries, type, body);
        assertThat(outcome.httpStatus()).as(outcome.problemCode()).isEqualTo(204);
        assertThat(outcome.duplicateDelivery()).isFalse();
    }

    private SplitGitHubWebhookService.WebhookOutcome send(String delivery, String type, Map<String, Object> body) {
        return send(repository, delivery, type, body);
    }

    private SplitGitHubWebhookService.WebhookOutcome send(UUID repository, String delivery, String type,
            Map<String, Object> body) {
        try {
            byte[] bytes = JSON.writeValueAsBytes(body);
            return webhooks.handleWebhook(repository, type, delivery,
                    GitHubRawWebhookVerifier.signHmacSha256(bytes, SECRET), "application/json", bytes, BASE.plusSeconds(60));
        } catch (Exception failed) {
            throw new IllegalStateException(failed);
        }
    }

    private Map<String, Object> webhook(String type) {
        return switch (type) {
            case "push" -> push("T-001 T-002 work", SHA);
            case "pull_request" -> Map.of("action", "opened", "repository", Map.of("id", remoteId), "pull_request",
                    new LinkedHashMap<>(Map.of("number", 42, "title", "T-001 T-002 work", "state", "open",
                            "merged", false, "html_url", "https://github.com/devflow/removal/pull/42",
                            "head", Map.of("ref", "feature/current", "sha", SHA), "base", Map.of("ref", "main"),
                            "updated_at", BASE.toString())));
            default -> Map.of("action", "completed", "repository", Map.of("id", remoteId), "workflow_run", Map.of(
                    "id", 5001, "run_attempt", 1, "head_sha", SHA, "head_branch", "main",
                    "conclusion", "failure", "updated_at", BASE.toString()));
        };
    }

    private Map<String, Object> push(String message, String sha) {
        return Map.of("repository", Map.of("id", remoteId), "ref", "refs/heads/main", "commits",
                Collections.singletonList(Map.of("id", sha, "message", message, "timestamp", BASE.toString())));
    }

    /** Board's answer from before the deletion. */
    private final class StaleReferences implements GitCiScopedReadGateway {
        @Override
        public Optional<UUID> findUserIdByGitHubId(long githubId) {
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
                found.put(key, new ResolvedTaskRef("T-001".equals(key) ? doomed : kept, boardId, workspaceId, key, false));
            }
            return found;
        }

        @Override
        public Optional<Boolean> checkTaskInWorkspace(UUID workspaceId, UUID task) {
            return Optional.of(true);
        }
    }
}
