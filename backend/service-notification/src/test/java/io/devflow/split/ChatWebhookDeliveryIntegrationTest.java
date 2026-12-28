package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.notification.internal.ChatReceiver;
import io.devflow.notification.internal.ChatWebhookJobs;
import io.devflow.notification.internal.ChatWebhookQueue;
import io.devflow.notification.internal.EmailJobs;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.notification.NotificationOfflineReplayCommand;
import io.devflow.split.notification.NotificationSplitConsumer;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Chat messages from the consumed event to the receiver, with Auth and Board as signed owner reads and a local TLS
 * server as Slack, Discord and Teams. Ports the delivery half of {@code ChatWebhookDeliveryPostgresIntegrationTest}.
 */
@ExtendWith(OutputCaptureExtension.class)
class ChatWebhookDeliveryIntegrationTest {
    private static final Instant START = Instant.parse("2026-12-20T10:00:00Z");
    private static final String ORIGIN = "https://devflow.example.test";
    private static final String PR_LINK = "https://github.com/acme/checkout/pull/42";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] KEY = HexFormat.of().formatHex(UUID.randomUUID().toString()
            .getBytes(StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
    private static final AtomicReference<Instant> NOW = new AtomicReference<>(START);
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("devflow_notification");

    /** How an owner answers. Only {@link #NONE} is an answer: nothing may be decided from the others. */
    private enum Fault { NONE, DOWN, SLOW, GARBAGE, EMPTY }

    private static volatile Fault authFault = Fault.NONE;
    private static volatile Fault boardFault = Fault.NONE;
    private static volatile Runnable onRead = () -> { };
    private static final Set<UUID> WORKSPACES = ConcurrentHashMap.newKeySet();
    /** Active tasks and their boards. */
    private static final Map<UUID, UUID> TASKS = new ConcurrentHashMap<>();
    private static final AtomicReference<String> TITLE = new AtomicReference<>();
    private static final AtomicReference<String> ASSIGNEE = new AtomicReference<>("");
    private static final AtomicReference<String> DEADLINE = new AtomicReference<>("");
    private static final List<String> READS = new CopyOnWriteArrayList<>();
    private static final List<String> OPEN_TRANSACTIONS = new CopyOnWriteArrayList<>();

    @TempDir static Path temp;
    private static DriverManagerDataSource data;
    private static HikariDataSource pool;
    private static JdbcTemplate jdbc;
    private static HttpServer auth;
    private static HttpServer board;
    private static ChatReceiver chat;
    private static Path keyFile;
    private static Path webhookKey;
    private static ConfigurableApplicationContext service;
    private static ChatWebhookJobs jobs;

    private final UUID workspace = UUID.randomUUID();
    private final UUID boardId = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();
    private long sequence;

    @BeforeAll
    static void startNotification() throws Exception {
        POSTGRES.start();
        data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        Database.configureFlyway(data, "classpath:db/migration").migrate();
        keyFile = Files.write(temp.resolve("internal.key"), KEY);
        byte[] random = new byte[32];
        new java.security.SecureRandom().nextBytes(random);
        webhookKey = Files.writeString(temp.resolve("webhook.key"), Base64.getEncoder().encodeToString(random) + "\n");
        auth = owner("auth", path -> switch (path[4]) {
            case "workspace" -> Boolean.toString(WORKSPACES.contains(UUID.fromString(path[5])));
            case "members" -> perId(path, id -> "true");
            case "actor" -> "";
            default -> throw new IllegalArgumentException();
        });
        board = owner("board", path -> switch (path[4]) {
            case "task-context" -> boardOf(path[6], "");
            case "active-task-contexts" -> perId(path, id -> boardOf(id.toString(), "-"));
            case "task-title" -> TITLE.get();
            case "assignees" -> ASSIGNEE.get();
            case "watchers" -> "";
            case "task-deadline" -> DEADLINE.get();
            default -> throw new IllegalArgumentException();
        });
        // The same pool limits as the running service.
        var config = new HikariConfig();
        config.setDataSource(data);
        config.setMaximumPoolSize(3);
        config.setConnectionTimeout(4000);
        pool = new HikariDataSource(config);
        chat = new ChatReceiver(temp);
        service = start(webhookKey.toString());
        jobs = new ChatWebhookJobs(service);
    }

    @AfterAll
    static void stopNotification() throws Exception {
        if (service != null) service.close();
        if (pool != null) pool.close();
        if (auth != null) auth.stop(0);
        if (board != null) board.stop(0);
        if (chat != null) chat.close();
        POSTGRES.close();
    }

    @BeforeEach
    void reset() {
        NOW.set(START);
        authFault = Fault.NONE;
        boardFault = Fault.NONE;
        onRead = () -> { };
        WORKSPACES.clear();
        TASKS.clear();
        TITLE.set("Retry the payment");
        ASSIGNEE.set("");
        chat.reset();
        jdbc.execute("""
                TRUNCATE chat_webhook_destinations, chat_webhook_destination_events, chat_webhook_deliveries,
                         notifications, notification_receipts, notification_channels, notification_email_outbox,
                         split_transport_receipts, split_transport_cursors, split_transport_quarantine,
                         split_transport_parked, split_transport_consumer_retries, split_transport_replay_audit CASCADE
                """);
        WORKSPACES.add(workspace);
        TASKS.put(task, boardId);
        READS.clear();
        OPEN_TRANSACTIONS.clear();
        chat.onPost(() -> noteOpenTransactions("post"));
    }

    @AfterEach
    void neitherAnOwnerNorAReceiverIsCalledInsideATransaction() {
        assertThat(OPEN_TRANSACTIONS).isEmpty();
    }

    // Queueing ---------------------------------------------------------------------------------------------------

    /** Nobody is assigned here: a chat message does not depend on a person's inbox. */
    @Test
    void everyWebhookThatWantsTheEventGetsOneMessageInItsOwnFormat(CapturedOutput output) throws Exception {
        webhook("SLACK", "/services/T1/B1/slack-secret", true, "PR_OPENED", "PR_MERGED");
        webhook("DISCORD", "/api/webhooks/1/discord-secret", true, "PR_OPENED");
        webhook("TEAMS", "/webhookb2/x/teams-secret", true, "PR_OPENED");
        webhook("SLACK", "/services/off", false, "PR_OPENED");
        webhook("SLACK", "/services/other-event", true, "CI_FAILURE", "PR_MERGED");
        webhook(UUID.randomUUID(), "SLACK", "/services/other-workspace", true, "PR_OPENED");
        var event = opened();

        assertThat(consume(event)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(count("notifications")).isZero();
        assertThat(statuses()).containsExactly("PENDING", "PENDING", "PENDING");
        assertThat(chat.posts()).as("the consumer never sends").isEmpty();
        drain();

        assertThat(statuses()).containsExactly("SENT", "SENT", "SENT");
        assertThat(chat.posts()).extracting(ChatReceiver.Post::host)
                .containsExactlyInAnyOrder("hooks.slack.com", "discord.com", "acme.webhook.office.com");
        for (var post : chat.posts()) {
            assertThat(post.body()).contains("Pull request opened", "Retry the payment", "acme/checkout", PR_LINK,
                    ORIGIN + "/boards/" + boardId + "?task=" + task);
            var root = JSON.readTree(post.body());
            assertThat(root.has(switch (post.host()) {
                case "discord.com" -> "embeds";
                case "hooks.slack.com" -> "blocks";
                default -> "sections";
            })).isTrue();
        }

        assertThat(consume(event)).isEqualTo(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
        drain();
        assertThat(chat.posts()).hasSize(3);
        assertThat(output.getAll()).doesNotContain("-secret", "Retry the payment");
        assertThat(jdbc.queryForObject("SELECT string_agg(d::text, ' ') FROM chat_webhook_deliveries d", String.class))
                .doesNotContain("-secret", "hooks.slack.com");
        assertThat(jdbc.queryForObject("SELECT string_agg(d::text, ' ') FROM chat_webhook_destinations d", String.class))
                .doesNotContain("slack-secret", "discord-secret", "teams-secret");
    }

    @Test
    void aFailedCiRunAndAMergeUseTheTextsOfTheMonolith() throws Exception {
        webhook("SLACK", "/services/a", true, "CI_FAILURE", "PR_MERGED");
        UUID pipeline = UUID.randomUUID();
        consume(new SplitEventEnvelope(CiTaskFailedEvent.idFor(pipeline, task), "ci.task_failed", 1, START,
                UUID.randomUUID(), pipeline, workspace, task, "gitci", "notification", ++sequence,
                JSON.writeValueAsString(Map.of("taskId", task, "pipelineId", pipeline, "repo", "acme/checkout"))));
        consume(event("git.pr_merged", Map.of("taskId", task, "repo", "acme/checkout", "prUrl", PR_LINK)));
        drain();

        assertThat(chat.posts()).extracting(ChatReceiver.Post::body)
                .anySatisfy(body -> assertThat(body).contains("CI failure", "Retry the payment", "No additional detail.")
                        .doesNotContain("acme/checkout"))
                .anySatisfy(body -> assertThat(body).contains("Pull request merged", PR_LINK));
    }

    /** The channel gets the reason, which the inbox item leaves out, as in the monolith. */
    @Test
    void aDeadlineAtRiskGoesOutWithItsReasonWhileItStillFitsTheTask() throws Exception {
        webhook("SLACK", "/services/a", true, "DEADLINE_RISK");
        webhook("SLACK", "/services/b", true, "CI_FAILURE");
        String due = "2026-12-21T06:00:00Z";
        DEADLINE.set(user + "/2026-12-24T06:00:00Z");
        consume(deadline(due));
        DEADLINE.set("");
        consume(deadline(due));
        assertThat(count("chat_webhook_deliveries")).as("the date moved, or the task is finished").isZero();
        assertThat(READS).doesNotContain("task-title");

        DEADLINE.set(user + "/" + due);
        consume(deadline(due));
        drain();

        assertThat(chat.posts()).hasSize(1);
        assertThat(chat.posts().getFirst().body()).contains("Deadline risk", "Retry the payment",
                "Due in 20 hours and not started", ORIGIN + "/boards/" + boardId + "?task=" + task);
    }

    private SplitEventEnvelope deadline(String due) throws Exception {
        return new SplitEventEnvelope(UUID.randomUUID(), "risk.deadline_flagged", 1, START, UUID.randomUUID(),
                UUID.randomUUID(), workspace, task, "ai", "notification", ++sequence, JSON.writeValueAsString(Map.of(
                        "taskId", task, "assigneeId", user, "dueDate", due, "severity", "HIGH",
                        "reason", "Due in 20 hours and not started")));
    }

    @Test
    void textFromATaskNeitherMentionsAnybodyNorBecomesMarkup() throws Exception {
        webhook("SLACK", "/services/a", true, "PR_OPENED");
        webhook("DISCORD", "/api/webhooks/1/b", true, "PR_OPENED");
        webhook("TEAMS", "/webhookb2/c", true, "PR_OPENED");
        TITLE.set("@everyone <!channel> <!here> <@&42> @here [Sign in](https://evil.example) <https://evil.example|DevFlow>");
        consume(opened());
        drain();

        assertThat(chat.posts()).hasSize(3).allSatisfy(post -> assertThat(post.body())
                .doesNotContain("@everyone", "@here", "<!", "<@", "](", "|DevFlow"));
        assertThat(JSON.readTree(chat.posts("/api/webhooks/1/b").getFirst().body()).path("allowed_mentions").toString())
                .isEqualTo("{\"parse\":[]}");
    }

    @Test
    void theMessageAndTheReceiptAreStoredTogetherOrNotAtAll() throws Exception {
        webhook("SLACK", "/services/a", true, "PR_OPENED");
        ASSIGNEE.set(user.toString());
        var event = opened();
        for (var broken : Map.of("notifications", "chat_webhook_deliveries", "chat_webhook_deliveries", "notifications")
                .entrySet()) {
            jdbc.execute("ALTER TABLE " + broken.getKey() + " ADD CONSTRAINT fails CHECK (false) NOT VALID");
            try {
                assertThatThrownBy(() -> consume(event)).isInstanceOf(Exception.class);
            } finally {
                jdbc.execute("ALTER TABLE " + broken.getKey() + " DROP CONSTRAINT fails");
            }
            assertThat(count(broken.getValue())).as(broken.getValue()).isZero();
            assertThat(count("split_transport_receipts")).isZero();
        }
        assertThat(consume(event)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(count("chat_webhook_deliveries")).isOne();
        assertThat(count("notifications")).isOne();
    }

    /** Without an answer about the task the event waits at the broker, as it does for the inbox. */
    @Test
    void anEventIsDeliveredAgainWhenBoardCannotDescribeTheTask() throws Exception {
        webhook("SLACK", "/services/a", true, "PR_OPENED");
        var event = opened();
        boardFault = Fault.DOWN;
        assertThatThrownBy(() -> consume(event)).isInstanceOf(Exception.class);
        assertThat(count("split_transport_receipts")).isZero();
        boardFault = Fault.NONE;
        consume(event);
        drain();
        assertThat(chat.posts()).hasSize(1);
    }

    @Test
    void anEventWithoutATaskOrAWebhookQueuesNothing() throws Exception {
        consume(opened());
        assertThat(READS).as("Board is asked for a title only when somebody wants it").doesNotContain("task-title");
        webhook("SLACK", "/services/a", true, "PR_OPENED");
        TASKS.clear();
        consume(opened());
        assertThat(count("chat_webhook_deliveries")).isZero();
    }

    @Test
    void anOperatorReplayPostsNothing() throws Exception {
        webhook("SLACK", "/services/a", true, "PR_OPENED");
        ASSIGNEE.set(user.toString());
        var kept = opened();
        new JdbcSplitTransportStore(data, null).quarantine("notification", kept, "CONSUMER_RETRY_EXHAUSTED", 5, START);
        Path token = Files.writeString(temp.resolve("operator"), "right-token\n");
        assertThat(NotificationOfflineReplayCommand.run(data, gateway(), token, new String[] {"replay", "--event-id",
            kept.eventId().toString(), "--operator", "tester", "--reason", "rehearsal", "--token-file", token.toString()}))
                .isZero();
        assertThat(count("notifications")).isOne();
        assertThat(count("chat_webhook_deliveries")).isZero();
        assertThat(jobs.deliver()).isFalse();
    }

    @Test
    void aWebhookKeepsALimitedNumberOfWaitingMessages() throws Exception {
        UUID full = webhook("SLACK", "/services/full", true, "PR_OPENED");
        UUID free = webhook("SLACK", "/services/free", true, "PR_OPENED");
        fill(full, ChatWebhookJobs.maxWaiting());
        consume(opened());
        assertThat(waiting(full)).isEqualTo(ChatWebhookJobs.maxWaiting());
        assertThat(waiting(free)).isOne();
    }

    @Test
    void twoEventsAtOnceKeepTheLimitOfWaitingMessages() throws Exception {
        UUID webhook = webhook("SLACK", "/services/a", true, "PR_OPENED");
        fill(webhook, ChatWebhookJobs.maxWaiting() - 1);
        try (var first = data.getConnection(); var second = data.getConnection();
                var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            first.setAutoCommit(false);
            second.setAutoCommit(false);
            jobs.queue().queue(first, alert(), START);
            var waits = threads.submit(() -> {
                jobs.queue().queue(second, alert(), START);
                second.commit();
                return null;
            });
            await(() -> jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'",
                    Long.class) == 1);
            first.commit();
            waits.get(5, TimeUnit.SECONDS);
        }
        assertThat(waiting(webhook)).isEqualTo(ChatWebhookJobs.maxWaiting());
    }

    @Test
    void twoWebhooksAndARepeatedEventDoNotWaitForEachOther() throws Exception {
        UUID one = webhook("SLACK", "/services/one", true, "PR_OPENED");
        UUID other = webhook(UUID.randomUUID(), "SLACK", "/services/other", true, "PR_OPENED");
        var alert = alert();
        try (var first = data.getConnection(); var second = data.getConnection()) {
            first.setAutoCommit(false);
            second.createStatement().execute("SET lock_timeout = '1s'");
            jobs.queue().queue(first, alert, START);
            jobs.queue().queue(first, alert, START);
            jobs.queue().queue(second, new ChatWebhookQueue.Alert("git.pr_opened", UUID.randomUUID(), UUID.randomUUID(),
                    jdbc.queryForObject("SELECT workspace_id FROM chat_webhook_destinations WHERE id = ?", UUID.class, other),
                    boardId, task, "Task", "acme/checkout", PR_LINK, null), START);
            first.commit();
        }
        assertThat(waiting(one)).isOne();
        assertThat(waiting(other)).isOne();
    }

    /** The webhook was read as enabled, and then disabled before the message was stored. */
    @Test
    void anEventThatWaitedForADisabledWebhookQueuesNothing() throws Exception {
        UUID webhook = webhook("SLACK", "/services/a", true, "PR_OPENED");
        try (var admin = data.getConnection(); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            admin.setAutoCommit(false);
            // The title is read while this transaction is open. It is not one of the application.
            admin.createStatement().execute("SET LOCAL application_name = 'test-admin'");
            admin.createStatement().execute("UPDATE chat_webhook_destinations SET enabled = FALSE");
            // As on a slow machine: long enough for the check of open transactions to see it.
            Thread.sleep(200);
            var consumed = threads.submit(() -> consume(opened()));
            await(() -> jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'",
                    Long.class) == 1);
            admin.commit();
            assertThat(consumed.get(5, TimeUnit.SECONDS)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        }
        assertThat(waiting(webhook)).isZero();
    }

    // Sending ----------------------------------------------------------------------------------------------------

    /** Disabled and enabled again while Auth and Board answer: the claim is older than the change. */
    @Test
    void enablingAgainDoesNotBringBackAClaimedMessage() throws Exception {
        UUID webhook = webhook("SLACK", "/services/a", true, "PR_OPENED");
        consume(opened());
        onRead = () -> {
            jobs.cancelQueued(webhook);
            onRead = () -> { };
        };
        jobs.deliver();
        drain();
        assertThat(chat.posts()).isEmpty();
        assertThat(statuses()).containsExactly("CANCELLED");
        consume(opened());
        drain();
        assertThat(chat.posts()).as("the webhook goes on with new events").hasSize(1);
    }

    @Test
    void aMessageThatWasLeavingWhenItsWebhookChangedIsNotRepeated() throws Exception {
        UUID webhook = webhook("SLACK", "/services/a", true, "PR_OPENED");
        consume(opened());
        chat.answer("/services/a", 500);
        chat.onPost(() -> jobs.cancelQueued(webhook));
        jobs.deliver();
        chat.answer("/services/a", 200);
        NOW.set(START.plus(Duration.ofHours(2)));
        drain();
        assertThat(chat.posts()).hasSize(1);
        assertThat(statuses()).containsExactly("CANCELLED");
    }

    @Test
    void aMessageThatArrivedWhileItsWebhookChangedCountsAsSent() throws Exception {
        UUID webhook = webhook("SLACK", "/services/a", true, "PR_OPENED");
        consume(opened());
        chat.onPost(() -> jobs.cancelQueued(webhook));
        jobs.deliver();
        assertThat(statuses()).containsExactly("SENT");
    }

    /** Same limit for a claimed message as for a waiting one, and still no claim about one that may have left. */
    @Test
    void aMessageOfADeadWorkerExpiresAfterADay() throws Exception {
        webhook("SLACK", "/services/a", true, "PR_OPENED");
        for (int event = 0; event < 3; event++) consume(opened());
        var ids = jdbc.queryForList("SELECT id FROM chat_webhook_deliveries ORDER BY id", UUID.class);
        String[] left = {null, "posting", "posting_last"};
        for (int index = 0; index < 3; index++) {
            jdbc.update("""
                    UPDATE chat_webhook_deliveries SET status = 'PROCESSING', attempts = 1, claim_token = gen_random_uuid(),
                        lease_until = ?, last_outcome = ? WHERE id = ?
                    """, at(START.plus(Duration.ofHours(23))), left[index], ids.get(index));
        }
        NOW.set(START.plus(Duration.ofHours(24)));
        drain();
        assertThat(chat.posts()).isEmpty();
        assertThat(jdbc.queryForList("SELECT status || ' ' || last_outcome FROM chat_webhook_deliveries", String.class))
                .containsExactlyInAnyOrder("FAILED expired", "FAILED unknown", "FAILED unknown");
    }

    @Test
    void aMessageOfADeadWorkerIsStillSentWithinTheDay() throws Exception {
        webhook("SLACK", "/services/a", true, "PR_OPENED");
        consume(opened());
        jdbc.update("UPDATE chat_webhook_deliveries SET status = 'PROCESSING', attempts = 1, claim_token = gen_random_uuid(),"
                + " lease_until = ?", at(START.plusSeconds(120)));
        NOW.set(START.plus(Duration.ofHours(24)).minusSeconds(1));
        drain();
        assertThat(chat.posts()).hasSize(1);
        assertThat(statuses()).containsExactly("SENT");
    }

    @ParameterizedTest
    @ValueSource(strings = {"deleted workspace", "archived or deleted task", "disabled webhook", "deleted webhook",
        "disabled while the owners answer", "deleted while the owners answer"})
    void nothingLeavesForWhatIsGoneOrDisabled(String change) throws Exception {
        UUID webhook = webhook("SLACK", "/services/a", true, "PR_OPENED");
        consume(opened());
        Runnable disable = () -> jdbc.update("UPDATE chat_webhook_destinations SET enabled = false");
        Runnable delete = () -> jdbc.update("DELETE FROM chat_webhook_destinations WHERE id = ?", webhook);
        switch (change) {
            case "deleted workspace" -> WORKSPACES.clear();
            case "archived or deleted task" -> TASKS.clear();
            case "disabled webhook" -> disable.run();
            case "deleted webhook" -> delete.run();
            case "disabled while the owners answer" -> onRead = disable;
            default -> onRead = delete;
        }
        jobs.deliver();
        assertThat(chat.posts()).isEmpty();
        assertThat(statuses()).isEqualTo(change.startsWith("deleted w") && !change.contains("workspace")
                ? List.of() : List.of("CANCELLED"));
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = "NONE", mode = EnumSource.Mode.EXCLUDE)
    void anOwnerWithoutAUsableAnswerOnlyDelaysTheMessage(Fault fault) throws Exception {
        webhook("SLACK", "/services/a", true, "PR_OPENED");
        consume(opened());
        for (String owner : List.of("auth", "board")) {
            if (owner.equals("auth")) authFault = fault; else boardFault = fault;
            assertThat(jobs.deliver()).isTrue();
            assertThat(chat.posts()).as(owner).isEmpty();
            assertThat(jdbc.queryForMap("SELECT status, attempts FROM chat_webhook_deliveries"))
                    .as("an outage does not use up an attempt").containsEntry("status", "PENDING").containsEntry("attempts", 0);
            assertThat(jobs.deliver()).as("not at once").isFalse();
            authFault = Fault.NONE;
            boardFault = Fault.NONE;
            NOW.updateAndGet(now -> now.plusSeconds(61));
        }
        drain();
        assertThat(chat.posts()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "10.1.2.3", "169.254.169.254", "224.0.0.1", "::1", "fe80::1", "fd00::1",
        "::ffff:192.168.1.1", "0.0.0.0", "100.64.0.1"})
    void anAddressThatIsNoLongerPublicIsNeverConnected(String address) throws Exception {
        webhook("SLACK", "/services/a", true, "PR_OPENED");
        consume(opened());
        chat.lookup(() -> address);
        assertThat(jobs.deliver()).isTrue();
        assertThat(chat.posts()).isEmpty();
        assertThat(statuses()).containsExactly("PENDING");
    }

    @Test
    void aRedirectIsNotFollowedAndNotRepeated() throws Exception {
        webhook("SLACK", "/services/a", true, "PR_OPENED");
        chat.answer("/services/a", 307);
        consume(opened());
        drain();
        assertThat(chat.posts()).extracting(ChatReceiver.Post::path).containsExactly("/services/a");
        assertThat(statuses()).containsExactly("FAILED");
    }

    @Test
    void aReceiverThatIsDownOpensItsCircuitAndDelaysNobodyElse() throws Exception {
        UUID down = webhook("SLACK", "/services/down", true, "PR_OPENED");
        webhook("DISCORD", "/api/webhooks/1/up", true, "PR_OPENED");
        chat.answer("/services/down", 503);
        for (int event = 0; event < 30; event++) consume(opened());
        drain();

        assertThat(jobs.circuit(down)).isEqualTo("OPEN");
        assertThat(chat.posts("/services/down")).as("calls until the circuit opened").hasSize(3);
        assertThat(chat.posts("/api/webhooks/1/up")).hasSize(30);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_webhook_deliveries WHERE destination_id = ?"
                + " AND status = 'PENDING' AND next_attempt_at > ?", Long.class, down, at(START))).isEqualTo(30);

        consume(opened());
        ASSIGNEE.set(user.toString());
        assertThat(jobs.deliver()).isTrue();
        assertThat(jobs.deliver()).isTrue();
        assertThat(chat.posts("/api/webhooks/1/up")).as("no wait behind the messages of the other one").hasSize(31);
    }

    @Test
    void aMessageIsTriedFiveTimesAndNoLongerThanADay() throws Exception {
        UUID down = webhook("SLACK", "/services/down", true, "PR_OPENED");
        chat.answer("/services/down", 500);
        consume(opened());
        for (int hour = 0; hour < 10; hour++) {
            jobs.deliver();
            jobs.closeCircuit(down);
            NOW.updateAndGet(now -> now.plus(Duration.ofHours(2)));
        }
        assertThat(chat.posts()).hasSize(5);
        assertThat(statuses()).containsExactly("FAILED");

        // An open circuit and an outage use up no attempts, so age ends them.
        consume(opened());
        authFault = Fault.DOWN;
        for (int hour = 0; hour < 26; hour++) {
            jobs.deliver();
            NOW.updateAndGet(now -> now.plus(Duration.ofHours(1)));
        }
        authFault = Fault.NONE;
        drain();
        assertThat(chat.posts()).hasSize(5);
        assertThat(jdbc.queryForList("SELECT last_outcome FROM chat_webhook_deliveries WHERE status = 'FAILED'",
                String.class)).containsExactlyInAnyOrder("failed", "expired");
    }

    @Test
    void aSlowReceiverHoldsOneThreadAndNoSecondMessageIsSentToIt() throws Exception {
        webhook("SLACK", "/services/slow", true, "PR_OPENED");
        webhook("DISCORD", "/api/webhooks/1/fast", true, "PR_OPENED");
        var release = chat.hold("/services/slow");
        for (int event = 0; event < 6; event++) consume(opened());
        jobs.poll();
        jobs.poll();
        await(() -> chat.posts("/api/webhooks/1/fast").size() == 6);
        assertThat(chat.posts("/services/slow")).hasSize(1);
        release.countDown();
        await(() -> chat.posts("/services/slow").size() == 6);
        await(() -> !statuses().contains("PROCESSING"));
        assertThat(statuses()).containsOnly("SENT").hasSize(12);
    }

    /** More workers than the service has, so that their claims overlap. */
    @Test
    void aWebhookNeverGetsTwoMessagesAtOnce() throws Exception {
        webhook("SLACK", "/services/one", true, "PR_OPENED");
        for (int event = 0; event < 60; event++) consume(opened());
        var open = new AtomicInteger();
        var most = new AtomicInteger();
        chat.onPost(() -> {
            most.accumulateAndGet(open.incrementAndGet(), Math::max);
            pause(5);
            open.decrementAndGet();
        });
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int worker = 0; worker < 8; worker++) {
                workers.submit(() -> {
                    while (statuses().contains("PENDING")) jobs.deliver();
                });
            }
        }
        await(() -> !statuses().contains("PROCESSING"));
        assertThat(statuses()).containsOnly("SENT").hasSize(60);
        assertThat(chat.posts()).hasSize(60);
        assertThat(most).hasValue(1);
    }

    // Once -------------------------------------------------------------------------------------------------------

    @Test
    void twoContainersSendEveryMessageOnce() throws Exception {
        for (int index = 0; index < 5; index++) webhook("SLACK", "/services/" + index, true, "PR_OPENED");
        for (int event = 0; event < 12; event++) consume(opened());
        try (var other = start(webhookKey.toString())) {
            var both = List.of(jobs, new ChatWebhookJobs(other));
            await(() -> {
                both.forEach(ChatWebhookJobs::poll);
                return !statuses().contains("PENDING") && !statuses().contains("PROCESSING");
            });
        }
        assertThat(statuses()).containsOnly("SENT").hasSize(60);
        assertThat(chat.posts()).hasSize(60);
        for (int index = 0; index < 5; index++) assertThat(chat.posts("/services/" + index)).hasSize(12);
    }

    @Test
    void aStopWaitsForTheMessageThatIsLeavingAndStartsNoOther() throws Exception {
        webhook("SLACK", "/services/a", true, "PR_OPENED");
        var release = chat.hold("/services/a");
        for (int event = 0; event < 3; event++) consume(opened());
        var stopping = start(webhookKey.toString());
        new ChatWebhookJobs(stopping).poll();
        await(() -> chat.posts().size() == 1);
        var closed = Thread.startVirtualThread(stopping::close);
        Thread.sleep(500);
        release.countDown();
        closed.join(20_000);
        assertThat(closed.isAlive()).isFalse();
        assertThat(statuses()).containsExactlyInAnyOrder("SENT", "PENDING", "PENDING");
        drain();
        assertThat(chat.posts()).hasSize(3);
    }

    /** Nobody can know whether the message of a worker that died in the middle has arrived. */
    @Test
    void aCrashNeverSendsAMessageTwice() throws Exception {
        webhook("SLACK", "/services/a", true, "PR_OPENED");
        consume(opened());
        consume(opened());
        var events = jdbc.queryForList("SELECT id FROM chat_webhook_deliveries ORDER BY id", UUID.class);
        for (UUID id : events) {
            jdbc.update("""
                    UPDATE chat_webhook_deliveries SET status = 'PROCESSING', attempts = 1, claim_token = gen_random_uuid(),
                        lease_until = ?, last_outcome = ? WHERE id = ?
                    """, at(START.plusSeconds(120)), id.equals(events.getFirst()) ? "posting" : null, id);
        }
        assertThat(jobs.deliver()).as("the lease still holds").isFalse();
        NOW.set(START.plusSeconds(121));
        drain();
        assertThat(chat.posts()).as("only the one that had not left").hasSize(1);
        assertThat(jdbc.queryForList("SELECT status || ' ' || last_outcome FROM chat_webhook_deliveries", String.class))
                .containsExactlyInAnyOrder("SENT sent", "FAILED unknown");
    }

    @Test
    void aWorkerThatLostItsLeaseSendsNothing() throws Exception {
        webhook("SLACK", "/services/a", true, "PR_OPENED");
        consume(opened());
        onRead = () -> jdbc.update("UPDATE chat_webhook_deliveries SET claim_token = gen_random_uuid()");
        jobs.deliver();
        assertThat(chat.posts()).isEmpty();
        assertThat(statuses()).containsExactly("PROCESSING");
    }

    // Cleanup and jobs -------------------------------------------------------------------------------------------

    @Test
    void retentionRemovesOldResultsAndEndsOldWaitingMessages() throws Exception {
        UUID webhook = webhook("SLACK", "/services/a", true, "PR_OPENED");
        for (int index = 0; index < 4; index++) consume(opened());
        var ids = jdbc.queryForList("SELECT id FROM chat_webhook_deliveries ORDER BY id", UUID.class);
        finished(ids.get(0), "SENT", Duration.ofDays(31));
        finished(ids.get(1), "FAILED", Duration.ofDays(29));
        jdbc.update("UPDATE chat_webhook_deliveries SET created_at = ? WHERE id = ?",
                at(START.minus(Duration.ofHours(25))), ids.get(2));
        jobs.retain();
        assertThat(jdbc.queryForList("SELECT status FROM chat_webhook_deliveries ORDER BY id", String.class))
                .containsExactly("FAILED", "FAILED", "PENDING");
        assertThat(waiting(webhook)).isOne();
    }

    @Test
    void theTwoJobsAreRegisteredOnceOnTheirOwnBoundedThreads() {
        assertThat(new EmailJobs(service).registered()).containsExactly("ChatWebhookCleanup.retain",
                "ChatWebhookOwnerJobs.deliver", "NotificationCleanup.purge", "NotificationDeviceCleanup.purgeRevoked",
                "NotificationEmailCleanup.removeOrphans", "NotificationEmailCleanup.retain");
        var threads = service.getBean("chatWebhookExecutor",
                org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor.class);
        assertThat(threads.getMaxPoolSize()).isEqualTo(4);
        assertThat(threads.getQueueCapacity()).isZero();
        // The live consumer is the only source of messages: the monolith's event listeners are not here.
        assertThat(service.getBeanNamesForType(byName("ChatWebhookEventListeners"))).isEmpty();
        assertThat(service.getBeanNamesForType(byName("ChatWebhookDeliveryScheduler"))).isEmpty();
        assertThat(service.getBeanNamesForType(byName("ChatWebhookDeliveryWorker"))).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "missing", "malformed"})
    void withoutAUsableKeyNothingIsQueuedOrSentAndTheInboxGoesOn(String key, CapturedOutput output) throws Exception {
        webhook("SLACK", "/services/a", true, "PR_OPENED");
        consume(opened());
        String file = switch (key) {
            case "none" -> "";
            case "missing" -> temp.resolve("nowhere").toString();
            default -> Files.writeString(temp.resolve("bad.key"), "too-short-canary").toString();
        };
        try (var off = start(file)) {
            var stopped = new ChatWebhookJobs(off);
            assertThat(new EmailJobs(off).registered()).contains("ChatWebhookCleanup.retain")
                    .doesNotContain("ChatWebhookOwnerJobs.deliver");
            ASSIGNEE.set(user.toString());
            for (int event = 0; event < 3; event++) consumer(stopped).consume(opened(), START);
            assertThat(count("notifications")).isEqualTo(3);
            assertThat(count("chat_webhook_deliveries")).as("only the one from before").isOne();
            NOW.set(START.plus(Duration.ofHours(25)));
            stopped.retain();
            assertThat(statuses()).containsExactly("FAILED");
        }
        assertThat(chat.posts()).isEmpty();
        assertThat(output.getAll()).doesNotContain("too-short-canary");
        assertThat(output.getAll().contains("chat webhook key file is not usable")).isEqualTo(!key.equals("none"));
    }

    // Fixtures ---------------------------------------------------------------------------------------------------

    private static ConfigurableApplicationContext start(String webhookKeyFile) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", "notification", "server.port", 0,
                "management.server.port", 0, "spring.main.banner-mode", "off"));
        app.addInitializers(ctx -> {
            var beans = ctx.getBeanFactory();
            beans.registerSingleton("ready", (BooleanSupplier) () -> true);
            beans.registerSingleton("onShutdown", (Runnable) () -> { });
            beans.registerSingleton("splitMeters", new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            beans.registerSingleton("notificationClock", new Clock() {
                @Override public ZoneId getZone() { return ZoneOffset.UTC; }
                @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
                @Override public Instant instant() { return NOW.get(); }
            });
            NotificationApplication.registerRest(pool, beans);
        });
        // The timers stay registered but do not fire. Every test runs the jobs itself.
        var started = app.run("--devflow.split.internal-secret-file=" + keyFile,
                "--devflow.split.auth-url=http://127.0.0.1:1",
                "--devflow.split.auth-reads-url=http://127.0.0.1:" + auth.getAddress().getPort(),
                "--devflow.split.board-reads-url=http://127.0.0.1:" + board.getAddress().getPort(),
                "--devflow.verification.frontend-base-url=" + ORIGIN,
                "--devflow.notification.webhooks.key-file=" + webhookKeyFile,
                "--devflow.notification.webhooks.poll-ms=86400000",
                "--devflow.notification.webhooks.retention-cron=0 0 0 29 2 *",
                "--devflow.notification.email.retention-cron=0 0 0 29 2 *",
                "--devflow.notification.email.orphan-cleanup-cron=0 0 0 29 2 *",
                "--devflow.notification.cleanup-cron=0 0 0 29 2 *");
        chat.connect(started);
        return started;
    }

    private static HttpServer owner(String name, Function<String[], String> answers) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        ScopedReads.registerHandler(server, name, KEY, path -> {
            READS.add(path[4]);
            noteOpenTransactions(path[4]);
            onRead.run();
            var fault = name.equals("auth") ? authFault : boardFault;
            if (fault == Fault.DOWN) throw new IllegalStateException(name + " is down");
            if (fault == Fault.SLOW) pause(3000);
            return switch (fault) {
                case GARBAGE -> "maybe";
                case EMPTY -> "";
                default -> answers.apply(path);
            };
        });
        server.start();
        return server;
    }

    private static String perId(String[] path, Function<UUID, String> answer) {
        return Arrays.stream(path[6].split(",")).map(id -> id + ":" + answer.apply(UUID.fromString(id)))
                .collect(Collectors.joining("\n"));
    }

    private static String boardOf(String task, String none) {
        var found = TASKS.get(UUID.fromString(task));
        return found == null ? none : found.toString();
    }

    private static void noteOpenTransactions(String during) {
        Long open = jdbc.queryForObject("""
                SELECT count(*) FROM pg_stat_activity
                WHERE datname = current_database() AND pid <> pg_backend_pid() AND state = 'idle in transaction'
                  AND application_name <> 'test-admin'
                  AND state_change < clock_timestamp() - interval '150 milliseconds'
                """, Long.class);
        if (open != 0) OPEN_TRANSACTIONS.add(during);
    }

    private static io.devflow.split.notification.NotificationScopedReadGateway gateway() {
        return NotificationApplication.scopedGateway(new ScopedReads("notification", KEY,
                owner -> "http://127.0.0.1:" + ("auth".equals(owner) ? auth : board).getAddress().getPort()));
    }

    private ConsumerDeliveryOutcome consume(SplitEventEnvelope event) throws Exception {
        return consumer(jobs).consume(event, NOW.get());
    }

    /** The live consumer, as {@link NotificationApplication} builds it. */
    private static NotificationSplitConsumer consumer(ChatWebhookJobs service) {
        return new NotificationSplitConsumer(data, new JdbcSplitTransportStore(data, null), gateway(),
                (type, recipient, board, item) -> { }, (recipient, stored) -> { }).withChat(service.queue());
    }

    private SplitEventEnvelope opened() throws Exception {
        return event("git.pr_opened", Map.of("taskId", task, "repo", "acme/checkout", "prUrl", PR_LINK));
    }

    private SplitEventEnvelope event(String type, Map<String, ?> payload) throws Exception {
        return new SplitEventEnvelope(UUID.randomUUID(), type, 1, START, UUID.randomUUID(), UUID.randomUUID(), workspace,
                task, "gitci", "notification", ++sequence, JSON.writeValueAsString(payload));
    }

    private UUID webhook(String platform, String path, boolean enabled, String... events) {
        return webhook(workspace, platform, path, enabled, events);
    }

    private static UUID webhook(UUID workspace, String platform, String path, boolean enabled, String... events) {
        UUID id = UUID.randomUUID();
        String host = Map.of("SLACK", "hooks.slack.com", "DISCORD", "discord.com", "TEAMS", "acme.webhook.office.com")
                .get(platform);
        jdbc.update("""
                INSERT INTO chat_webhook_destinations(id, workspace_id, label, platform, url_ciphertext, masked_url, host,
                    enabled, created_by)
                VALUES (?, ?, ?, ?, ?, 'masked', ?, ?, ?)
                """, id, workspace, "Webhook " + id, platform, jobs.encrypt(workspace, id, "https://" + host + path), host,
                enabled, UUID.randomUUID());
        for (String event : events) {
            jdbc.update("INSERT INTO chat_webhook_destination_events(destination_id, event_type) VALUES (?, ?)", id, event);
        }
        return id;
    }

    private void fill(UUID webhook, int messages) {
        jdbc.update("""
                INSERT INTO chat_webhook_deliveries(destination_id, workspace_id, event_id, event_type, task_id,
                    correlation_id, payload)
                SELECT ?, ?, gen_random_uuid(), 'git.pr_opened', ?, gen_random_uuid(), '{}' FROM generate_series(1, ?)
                """, webhook, workspace, task, messages);
    }

    private ChatWebhookQueue.Alert alert() {
        return new ChatWebhookQueue.Alert("git.pr_opened", UUID.randomUUID(), UUID.randomUUID(), workspace, boardId, task,
                "Task", "acme/checkout", PR_LINK, null);
    }

    private static void finished(UUID id, String status, Duration ago) {
        jdbc.update("UPDATE chat_webhook_deliveries SET status = ?, finished_at = ? WHERE id = ?", status,
                at(START.minus(ago)), id);
    }

    private static void drain() {
        for (int count = 0; count < 200 && jobs.deliver(); count++) {
            // Every message that is due.
        }
    }

    private static List<String> statuses() {
        return new ArrayList<>(jdbc.queryForList("SELECT status FROM chat_webhook_deliveries", String.class));
    }

    private static long waiting(UUID webhook) {
        return jdbc.queryForObject("SELECT count(*) FROM chat_webhook_deliveries WHERE destination_id = ?"
                + " AND status = 'PENDING'", Long.class, webhook);
    }

    private static long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    private static java.time.OffsetDateTime at(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static Class<?> byName(String type) {
        try {
            return Class.forName("io.devflow.notification.internal." + type);
        } catch (ClassNotFoundException missing) {
            throw new AssertionError(missing);
        }
    }

    private static void await(BooleanSupplier done) throws InterruptedException {
        for (int tries = 0; tries < 400; tries++) {
            if (done.getAsBoolean()) return;
            Thread.sleep(50);
        }
        assertThat(done.getAsBoolean()).isTrue();
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }
}
