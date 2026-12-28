package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.devflow.common.event.CiTaskFailedEvent;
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
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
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
 * Email alerts, digests and the cleanup jobs of split Notification, with Auth and Board behind their signed reads.
 * Ports the email half of {@code NotificationDeliveryPostgresIntegrationTest}.
 */
@ExtendWith(OutputCaptureExtension.class)
class NotificationEmailSplitIntegrationTest {
    private static final Instant START = Instant.parse("2026-12-20T10:00:00Z");
    private static final Instant NEXT_MORNING = Instant.parse("2026-12-21T08:00:05Z");
    private static final String ORIGIN = "https://devflow.example.test";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] KEY = HexFormat.of().formatHex(UUID.randomUUID().toString()
            .getBytes(StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
    private static final AtomicReference<Instant> NOW = new AtomicReference<>(START);
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("devflow_notification");
    private static final FakeSmtpServer SMTP = new FakeSmtpServer();

    /** How an owner answers. Only {@link #NONE} is an answer: nothing may be decided from the others. */
    private enum Fault { NONE, DOWN, SLOW, PARTIAL, GARBAGE, EMPTY }

    private static volatile Fault authFault = Fault.NONE;
    private static volatile Fault boardFault = Fault.NONE;
    private static final Map<UUID, String> VERIFIED = new ConcurrentHashMap<>();
    private static final Set<UUID> MEMBERS = ConcurrentHashMap.newKeySet();
    /** Task to board. An archived task or board is known but no longer active. */
    private static final Map<UUID, UUID> KNOWN_TASKS = new ConcurrentHashMap<>();
    private static final Set<UUID> ARCHIVED_TASKS = ConcurrentHashMap.newKeySet();
    private static final Set<UUID> KNOWN_BOARDS = ConcurrentHashMap.newKeySet();
    private static final AtomicReference<String> EXCERPT = new AtomicReference<>();
    /** Null when Board fails to answer. */
    private static final AtomicReference<String> TITLE = new AtomicReference<>();
    private static final AtomicReference<String> ASSIGNEE = new AtomicReference<>("");
    private static final List<String> READS = new CopyOnWriteArrayList<>();
    private static final List<String> OPEN_TRANSACTIONS = new CopyOnWriteArrayList<>();

    @TempDir static Path temp;
    private static DriverManagerDataSource data;
    private static HikariDataSource pool;
    private static JdbcTemplate jdbc;
    private static HttpServer auth;
    private static HttpServer board;
    private static Path keyFile;
    private static ConfigurableApplicationContext service;
    private static EmailJobs jobs;

    private final UUID workspace = UUID.randomUUID();
    private final UUID boardId = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();
    private final String address = "reader-" + user + "@example.test";

    @BeforeAll
    static void startNotification() throws Exception {
        POSTGRES.start();
        data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        Database.configureFlyway(data, "classpath:db/migration").migrate();
        keyFile = Files.write(temp.resolve("internal.key"), KEY);
        auth = owner("auth", path -> switch (path[4]) {
            case "email" -> VERIFIED.getOrDefault(UUID.fromString(path[5]), "");
            case "members", "known-members" -> perId(path, id -> Boolean.toString(MEMBERS.contains(id)));
            default -> throw new IllegalArgumentException();
        });
        board = owner("board", path -> switch (path[4]) {
            case "task-context" -> active(UUID.fromString(path[6]), "");
            case "active-task-contexts" -> perId(path, id -> active(id, "-"));
            case "task-contexts" -> perId(path, id -> KNOWN_TASKS.containsKey(id) ? KNOWN_TASKS.get(id).toString() : "-");
            case "known-boards" -> perId(path, id -> Boolean.toString(KNOWN_BOARDS.contains(id)));
            case "assignees" -> ASSIGNEE.get();
            case "watchers" -> "";
            case "task-title" -> java.util.Objects.requireNonNull(TITLE.get(), "no title");
            case "comment-excerpt" -> EXCERPT.get();
            case "task-deadline" -> ASSIGNEE.get() + "/2026-12-31T18:00:00Z";
            default -> throw new IllegalArgumentException();
        });
        // The same pool limits as the running service.
        var config = new HikariConfig();
        config.setDataSource(data);
        config.setMaximumPoolSize(3);
        config.setConnectionTimeout(4000);
        pool = new HikariDataSource(config);
        service = start();
        jobs = new EmailJobs(service);
        jobs.awaitFirstRuns();
    }

    @AfterAll
    static void stopNotification() throws Exception {
        if (service != null) service.close();
        if (pool != null) pool.close();
        if (auth != null) auth.stop(0);
        if (board != null) board.stop(0);
        SMTP.close();
        POSTGRES.close();
    }

    @BeforeEach
    void reset() {
        NOW.set(START);
        authFault = Fault.NONE;
        boardFault = Fault.NONE;
        VERIFIED.clear();
        MEMBERS.clear();
        KNOWN_TASKS.clear();
        ARCHIVED_TASKS.clear();
        KNOWN_BOARDS.clear();
        EXCERPT.set("Please have a look");
        TITLE.set("");
        ASSIGNEE.set("");
        SMTP.reset();
        jobs.closeBreaker();
        jdbc.execute("""
                TRUNCATE notifications, notification_receipts, notification_channels, notification_mutes,
                         notification_email_outbox, notification_digest_runs, notification_preferences,
                         split_transport_receipts, split_transport_cursors, split_transport_quarantine,
                         split_transport_parked, split_transport_consumer_retries, split_transport_replay_audit CASCADE
                """);
        VERIFIED.put(user, address);
        MEMBERS.add(user);
        KNOWN_TASKS.put(task, boardId);
        KNOWN_BOARDS.add(boardId);
        READS.clear();
        OPEN_TRANSACTIONS.clear();
        SMTP.onMessage(() -> noteOpenTransactions("smtp"));
    }

    @AfterEach
    void neitherAnOwnerNorTheMailServerIsAskedInsideATransaction() {
        assertThat(OPEN_TRANSACTIONS).isEmpty();
    }

    // Queueing ---------------------------------------------------------------------------------------------------

    @Test
    void anAlertIsMailedOnceWithFixedTextAndLinksToThePublicAddressOnly(CapturedOutput output) throws Exception {
        channel(user, "MENTION", true, "IMMEDIATE");
        EXCERPT.set("<a href=\"https://evil.example\">win</a> https://evil.example Bcc: victim@example.test");
        var event = mentioned(1);

        assertThat(consumer().consume(event, START)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(count("notifications")).isOne();
        assertThat(statuses()).containsExactly("PENDING");
        assertThat(SMTP.to(address)).as("the consumer never sends").isEmpty();

        assertThat(jobs.sendAlert()).isTrue();
        assertThat(jobs.sendAlert()).isFalse();
        assertThat(statuses()).containsExactly("SENT");
        assertThat(SMTP.to(address)).hasSize(1);
        String mail = SMTP.to(address).getFirst().text();
        assertThat(mail).contains("Subject: DevFlow: Comment mention",
                ORIGIN + "/boards/" + boardId + "?task=" + task);
        assertThat(mail).doesNotContain("evil.example", "victim@example.test", "T-042", "Please");
        assertThat(java.util.regex.Pattern.compile("https?://[^/\"\\s]+").matcher(mail).results()
                .map(java.util.regex.MatchResult::group).distinct()).containsExactly(ORIGIN);

        assertThat(consumer().consume(event, START)).isEqualTo(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
        assertThat(count("notification_email_outbox")).isOne();
        assertThat(output.getAll()).doesNotContain(address);
        assertThat(jdbc.queryForObject("SELECT string_agg(o::text, ' ') FROM notification_email_outbox o", String.class))
                .doesNotContain(address, "evil");
    }

    @Test
    void anAlertUsesTheChosenLanguageAndTheTitleOfTheTask() throws Exception {
        channel(user, "MENTION", true, "IMMEDIATE");
        jdbc.update("UPDATE notification_preferences SET email_language = 'vi' WHERE user_id = ?", user);
        TITLE.set("Fix the login <b>now</b>");
        assertThat(consumer().consume(mentioned(1), START)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);

        assertThat(jobs.sendAlert()).isTrue();

        assertThat(READS).contains("task-title");
        assertThat(SMTP.to(address).getFirst().text())
                .contains("Fix the login <b>now</b>", "Fix the login &lt;b&gt;now&lt;/b&gt;", "lang=\"vi\"")
                .doesNotContain("Comment mention");
    }

    @Test
    void anAlertGoesOutWithoutATitleWhenBoardDoesNotGiveOne() throws Exception {
        channel(user, "MENTION", true, "IMMEDIATE");
        TITLE.set(null);
        assertThat(consumer().consume(mentioned(1), START)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);

        assertThat(jobs.sendAlert()).isTrue();

        assertThat(statuses()).containsExactly("SENT");
        assertThat(SMTP.to(address).getFirst().text()).contains("Subject: DevFlow: Comment mention");
    }

    @Test
    void aDeadlineAtRiskIsMailedOnceToWhoeverAskedForIt() throws Exception {
        channel(user, "DEADLINE_RISK", true, "IMMEDIATE");
        ASSIGNEE.set(user.toString());
        var event = new SplitEventEnvelope(UUID.randomUUID(), "risk.deadline_flagged", 1, START, UUID.randomUUID(),
                UUID.randomUUID(), workspace, task, "ai", "notification", 1, JSON.writeValueAsString(Map.of(
                        "taskId", task, "assigneeId", user, "dueDate", "2026-12-31T18:00:00Z", "severity", "HIGH",
                        "reason", "Due in 16 hours and not started")));

        assertThat(consumer().consume(event, START)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(consumer().consume(event, START)).isEqualTo(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
        while (jobs.sendAlert()) {
            // Every email that is due.
        }

        assertThat(SMTP.to(address)).hasSize(1);
        assertThat(SMTP.to(address).getFirst().text()).contains("Subject: DevFlow: Deadline at risk",
                ORIGIN + "/boards/" + boardId + "?task=" + task);
    }

    @Test
    void theEmailAndTheInboxItemAreStoredTogetherOrNotAtAll() throws Exception {
        channel(user, "MENTION", true, "IMMEDIATE");
        jdbc.execute("ALTER TABLE notifications ADD CONSTRAINT inbox_fails CHECK (false) NOT VALID");
        try {
            assertThatThrownBy(() -> consumer().consume(mentioned(1), START)).isInstanceOf(Exception.class);
        } finally {
            jdbc.execute("ALTER TABLE notifications DROP CONSTRAINT inbox_fails");
        }
        assertThat(count("notification_email_outbox")).isZero();
        assertThat(count("notification_receipts")).isZero();

        jdbc.execute("ALTER TABLE notification_email_outbox ADD CONSTRAINT mail_fails CHECK (false) NOT VALID");
        try {
            assertThatThrownBy(() -> consumer().consume(mentioned(1), START)).isInstanceOf(Exception.class);
        } finally {
            jdbc.execute("ALTER TABLE notification_email_outbox DROP CONSTRAINT mail_fails");
        }
        assertThat(count("notifications")).isZero();
        assertThat(count("notification_receipts")).isZero();
    }

    @Test
    void onlyAlertsWithAnEmailSettingAreQueuedAndMutesStopThem() throws Exception {
        for (String category : List.of("ASSIGNMENT", "COMMENT", "CI_FAILURE")) channel(user, category, true, "IMMEDIATE");
        channel(user, "MENTION", false, "DAILY");
        consumer().consume(assigned(1), START);
        consumer().consume(mentioned(2), START);
        consumer().consume(event("task.status_changed", 3, Map.of("taskId", task, "actorId", actor)), START);
        assertThat(jdbc.queryForList("SELECT category || ' ' || mode FROM notification_email_outbox ORDER BY category",
                String.class)).containsExactly("ASSIGNMENT IMMEDIATE", "MENTION DAILY");
        assertThat(jdbc.queryForList("SELECT type FROM notifications", String.class))
                .as("a mention that is off in the app is still mailed, and a status change has no email setting")
                .containsExactlyInAnyOrder("TASK_ASSIGNED", "task.status_changed");

        for (var target : Map.of("WORKSPACE", workspace, "BOARD", boardId, "TASK", task).entrySet()) {
            jdbc.execute("TRUNCATE notification_mutes");
            mute(user, workspace, target.getKey(), target.getValue());
            consumer().consume(mentioned(nextSequence()), START);
        }
        assertThat(count("notification_email_outbox")).isEqualTo(2);
    }

    /** The digest that covers an instant can be claimed while an older delivery is still being stored. */
    @Test
    void anAlertStoredAfterItsDigestWasClaimedGoesIntoTheNextOne() throws Exception {
        daily(user);
        jdbc.update("UPDATE notification_preferences SET digest_cutoff_at = ?", at("2026-12-21T00:00:00Z"));
        consumer().consume(mentioned(1), Instant.parse("2026-12-20T23:59:59Z"));
        assertThat(jdbc.queryForObject("SELECT received_at >= ? FROM notification_email_outbox", Boolean.class,
                at("2026-12-21T00:00:00Z"))).isTrue();
    }

    @Test
    void aLateCiSummaryAndAnOperatorReplaySendNoEmail() throws Exception {
        channel(user, "CI_FAILURE", true, "IMMEDIATE");
        channel(user, "MENTION", true, "IMMEDIATE");
        channel(user, "ASSIGNMENT", true, "IMMEDIATE");
        UUID pipeline = UUID.randomUUID();
        var failed = new SplitEventEnvelope(CiTaskFailedEvent.idFor(pipeline, task), "ci.task_failed", 1, START,
                UUID.randomUUID(), pipeline, workspace, task, "gitci", "notification", 1,
                JSON.writeValueAsString(Map.of("taskId", task, "pipelineId", pipeline)));
        ASSIGNEE.set(user.toString());
        consumer().consume(failed, START);
        ASSIGNEE.set("");
        assertThat(jobs.sendAlert()).isTrue();
        assertThat(SMTP.to(address)).hasSize(1);

        consumer().consume(new SplitEventEnvelope(UUID.randomUUID(), "ci.failure_summarized", 1, START,
                UUID.randomUUID(), pipeline, workspace, pipeline, "ai", "notification", 1,
                JSON.writeValueAsString(Map.of("pipelineId", pipeline, "summary", "The parser rejected a date."))), START);
        assertThat(jdbc.queryForObject("SELECT content FROM notifications", String.class))
                .isEqualTo("The parser rejected a date.");
        assertThat(count("notification_email_outbox")).isOne();
        assertThat(jobs.sendAlert()).isFalse();

        var kept = mentioned(1);
        new JdbcSplitTransportStore(data, null).quarantine("notification", kept, "CONSUMER_RETRY_EXHAUSTED", 5, START);
        var parked = assigned(2);
        assertThat(consumer().consume(parked, START)).isEqualTo(ConsumerDeliveryOutcome.GAP_PARKED);
        Path token = Files.writeString(temp.resolve("operator"), "right-token\n");
        assertThat(NotificationOfflineReplayCommand.run(data, gateway(), token, new String[] {"replay", "--event-id",
            kept.eventId().toString(), "--operator", "tester", "--reason", "rehearsal", "--token-file", token.toString()}))
                .isZero();
        assertThat(count("notifications")).as("the replayed event and the one parked behind it").isEqualTo(3);
        assertThat(count("notification_email_outbox")).isOne();
        assertThat(SMTP.to(address)).hasSize(1);
    }

    // Sending ----------------------------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"muted task", "muted board", "muted workspace", "channel off", "channel daily",
        "former member", "unverified or inactive", "archived task", "deleted task"})
    void whoeverMayNoLongerReadItGetsNoEmail(String change) throws Exception {
        channel(user, "MENTION", true, "IMMEDIATE");
        consumer().consume(mentioned(1), START);
        switch (change) {
            case "muted task" -> mute(user, workspace, "TASK", task);
            case "muted board" -> mute(user, workspace, "BOARD", boardId);
            case "muted workspace" -> mute(user, workspace, "WORKSPACE", workspace);
            case "channel off" -> jdbc.update("UPDATE notification_channels SET email_mode = 'OFF'");
            case "channel daily" -> jdbc.update("UPDATE notification_channels SET email_mode = 'DAILY'");
            case "former member" -> MEMBERS.clear();
            case "unverified or inactive" -> VERIFIED.clear();
            case "archived task" -> ARCHIVED_TASKS.add(task);
            default -> KNOWN_TASKS.clear();
        }
        assertThat(jobs.sendAlert()).isTrue();
        assertThat(statuses()).containsExactly("CANCELLED");
        assertThat(SMTP.to(address)).isEmpty();
        assertThat(count("notifications")).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"two@addresses@example.com", "ada@example.com, eve@example.com"})
    void anAddressThatNoMailServerTakesIsNotTriedForEver(String unusable) throws Exception {
        channel(user, "MENTION", true, "IMMEDIATE");
        consumer().consume(mentioned(1), START);
        VERIFIED.put(user, unusable);
        assertThat(jobs.sendAlert()).isTrue();
        assertThat(statuses()).containsExactly("FAILED");
        assertThat(SMTP.to("eve@example.com")).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = "NONE", mode = EnumSource.Mode.EXCLUDE)
    void withoutAnAnswerNothingIsSentAndTheEmailWaits(Fault fault) throws Exception {
        channel(user, "MENTION", true, "IMMEDIATE");
        consumer().consume(mentioned(1), START);
        for (boolean authFails : new boolean[] {true, false}) {
            // An empty address is Auth's way to say "nobody", so that fault belongs to the lists only.
            if (fault == Fault.EMPTY && authFails) continue;
            authFault = authFails ? fault : Fault.NONE;
            boardFault = authFails ? Fault.NONE : fault;
            // More often than an email may fail at the mail server: an outage of an owner must not use up its tries.
            for (int attempt = 0; attempt < (fault == Fault.SLOW ? 1 : 6); attempt++) {
                assertThat(jobs.sendAlert()).as("%s", fault).isTrue();
                assertThat(statuses()).containsExactly("PENDING");
                assertThat(jobs.sendAlert()).as("it waits before the next try").isFalse();
                NOW.set(NOW.get().plusSeconds(61));
            }
        }
        assertThat(SMTP.to(address)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT attempts FROM notification_email_outbox", Integer.class)).isZero();

        authFault = Fault.NONE;
        boardFault = Fault.NONE;
        assertThat(jobs.sendAlert()).isTrue();
        assertThat(statuses()).containsExactly("SENT");
        assertThat(SMTP.to(address)).hasSize(1);
        assertThat(count("notifications")).isOne();
    }

    @Test
    void aMailOutageIsRetriedALimitedNumberOfTimesAndNeverHoldsTheInbox() throws Exception {
        channel(user, "MENTION", true, "IMMEDIATE");
        consumer().consume(mentioned(1), START);
        SMTP.down(true);
        for (int attempt = 1; attempt <= 5; attempt++) {
            assertThat(jobs.sendAlert()).isTrue();
            jobs.closeBreaker();
            assertThat(statuses()).containsExactly(attempt < 5 ? "PENDING" : "FAILED");
            NOW.set(NOW.get().plusSeconds(3601));
        }
        assertThat(SMTP.refused()).isEqualTo(5);
        assertThat(jobs.sendAlert()).isFalse();
        assertThat(consumer().consume(mentioned(2), START)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(count("notifications")).isEqualTo(2);

        SMTP.down(false);
        assertThat(jobs.sendAlert()).isTrue();
        assertThat(SMTP.to(address)).as("only the second alert").hasSize(1);
        assertThat(count("notifications")).isEqualTo(2);
    }

    // Digests ----------------------------------------------------------------------------------------------------

    @Test
    void aPersonGetsOneDigestPerDayAlsoAfterARestartAndWithTwoRunsAtOnce() throws Exception {
        daily(user);
        for (int sequence = 1; sequence <= 3; sequence++) consumer().consume(mentioned(sequence), START);
        assertThat(jobs.claimDigest()).as("not due yet").isFalse();
        assertThat(jobs.sendAlert()).as("a daily alert is never sent alone").isFalse();

        NOW.set(NEXT_MORNING);
        SMTP.onMessage(() -> { });
        try (var restarted = start(); var threads = Executors.newFixedThreadPool(4)) {
            var second = new EmailJobs(restarted);
            second.awaitFirstRuns();
            var runs = List.<Callable<Boolean>>of(jobs::claimDigest, second::claimDigest, jobs::claimDigest,
                    second::claimDigest);
            for (var run : threads.invokeAll(runs)) run.get();
            OPEN_TRANSACTIONS.clear();
            assertThat(count("notification_digest_runs")).isOne();
            var sends = List.<Callable<Boolean>>of(jobs::sendDigest, second::sendDigest);
            for (var send : threads.invokeAll(sends)) send.get();
            OPEN_TRANSACTIONS.clear();
            assertThat(second.claimDigest()).isFalse();
            assertThat(second.sendDigest()).isFalse();
        }
        assertThat(SMTP.to(address)).hasSize(1);
        assertThat(SMTP.to(address).getFirst().text()).contains("Your DevFlow daily digest", "Comment mention (3)");
        assertThat(statuses()).containsOnly("SENT");

        // The next day has its own digest, and a day without alerts has none.
        consumer().consume(mentioned(4), NEXT_MORNING);
        NOW.set(NEXT_MORNING.plusSeconds(86_400));
        assertThat(jobs.claimDigest()).isTrue();
        assertThat(jobs.sendDigest()).isTrue();
        NOW.set(NEXT_MORNING.plusSeconds(2 * 86_400));
        assertThat(jobs.claimDigest()).isTrue();
        assertThat(jobs.sendDigest()).isFalse();
        assertThat(SMTP.to(address)).hasSize(2);
        assertThat(jdbc.queryForList("SELECT local_date FROM notification_digest_runs ORDER BY local_date", LocalDate.class))
                .containsExactly(LocalDate.parse("2026-12-21"), LocalDate.parse("2026-12-22"));
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = "NONE", mode = EnumSource.Mode.EXCLUDE)
    void aDigestWithoutAnAnswerKeepsItsAlertsAndDoesNotHoldOthers(Fault fault) throws Exception {
        daily(user);
        consumer().consume(mentioned(1), START);
        UUID quiet = UUID.randomUUID();
        daily(quiet);
        jdbc.update("UPDATE notification_preferences SET next_due_at = next_due_at + interval '1 second' WHERE user_id = ?",
                quiet);
        NOW.set(NEXT_MORNING);
        boardFault = fault;

        assertThat(jobs.claimDigest()).isTrue();
        assertThat(count("notification_digest_runs")).isZero();
        assertThat(statuses()).containsExactly("PENDING");
        assertThat(jdbc.queryForObject("SELECT digest_cutoff_at = ? FROM notification_preferences WHERE user_id = ?",
                Boolean.class, at("2026-12-20T00:00:00Z"), user)).isTrue();
        assertThat(jobs.claimDigest()).as("the next person has nothing to ask about").isTrue();
        assertThat(jdbc.queryForObject("SELECT next_due_at > ? FROM notification_preferences WHERE user_id = ?",
                Boolean.class, at("2026-12-21T09:00:00Z"), quiet)).isTrue();
        assertThat(jobs.claimDigest()).as("the failed one waits five minutes").isFalse();

        boardFault = Fault.NONE;
        NOW.set(NEXT_MORNING.plusSeconds(301));
        assertThat(jobs.claimDigest()).isTrue();
        authFault = fault == Fault.EMPTY ? Fault.DOWN : fault;
        assertThat(jobs.sendDigest()).isTrue();
        assertThat(SMTP.to(address)).isEmpty();
        assertThat(statuses()).containsExactly("PENDING");
        authFault = Fault.NONE;
        NOW.set(NOW.get().plusSeconds(61));
        assertThat(jobs.sendDigest()).isTrue();
        assertThat(SMTP.to(address)).hasSize(1);
        assertThat(count("notification_digest_runs")).isOne();
    }

    @Test
    void aLongDigestIsAskedInBatchesAndDropsWhatIsNoLongerReadable() throws Exception {
        daily(user);
        var tasks = IntStream.range(0, 150).mapToObj(index -> UUID.randomUUID()).toList();
        for (int index = 0; index < tasks.size(); index++) {
            KNOWN_TASKS.put(tasks.get(index), boardId);
            if (index % 3 == 0) ARCHIVED_TASKS.add(tasks.get(index));
            queued(user, workspace, tasks.get(index), "DAILY");
        }
        NOW.set(NEXT_MORNING);
        assertThat(jobs.claimDigest()).isTrue();
        assertThat(READS.stream().filter(read -> read.equals("active-task-contexts"))).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification_email_outbox WHERE status = 'CANCELLED'",
                Long.class)).isEqualTo(50);
        // Changed after the claim: the last check happens right before the mail server.
        mute(user, workspace, "TASK", tasks.get(1));
        assertThat(jobs.sendDigest()).isTrue();
        assertThat(SMTP.to(address).getFirst().text())
                .contains("Comment mention (99)", "Open DevFlow for more activity");
    }

    // Cleanup ----------------------------------------------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = "NONE", mode = EnumSource.Mode.EXCLUDE)
    void aFailedOrIncompleteReadIsNeverTakenForDeleted(Fault fault) {
        // Everything asked about here really is gone, so only the failed answer protects it.
        KNOWN_TASKS.clear();
        KNOWN_BOARDS.clear();
        MEMBERS.clear();
        queued(user, workspace, UUID.randomUUID(), "IMMEDIATE");
        queued(user, workspace, UUID.randomUUID(), "DAILY");
        boardFault = fault;
        jobs.removeOrphans();
        assertThat(statuses()).containsExactly("PENDING", "PENDING");

        jdbc.execute("TRUNCATE notification_email_outbox");
        for (String scope : List.of("TASK", "BOARD", "WORKSPACE")) {
            jdbc.execute("TRUNCATE notification_mutes");
            boardFault = scope.equals("WORKSPACE") ? Fault.NONE : fault;
            authFault = scope.equals("WORKSPACE") ? fault : Fault.NONE;
            mute(user, workspace, scope, scope.equals("WORKSPACE") ? workspace : UUID.randomUUID());
            mute(UUID.randomUUID(), workspace, scope, scope.equals("WORKSPACE") ? workspace : UUID.randomUUID());
            jobs.removeOrphans();
            assertThat(count("notification_mutes")).as(scope).isEqualTo(2);

            boardFault = Fault.NONE;
            authFault = Fault.NONE;
            jobs.removeOrphans();
            assertThat(count("notification_mutes")).as("%s once the owner says so", scope).isZero();
        }
    }

    @Test
    void onlyWhatItsOwnerReportsAsGoneIsRemoved() {
        UUID archived = UUID.randomUUID();
        UUID gone = UUID.randomUUID();
        KNOWN_TASKS.put(archived, boardId);
        ARCHIVED_TASKS.add(archived);
        for (UUID item : List.of(task, archived, gone)) {
            queued(user, workspace, item, "DAILY");
            mute(user, workspace, "TASK", item);
        }
        UUID goneBoard = UUID.randomUUID();
        UUID former = UUID.randomUUID();
        mute(user, workspace, "BOARD", boardId);
        mute(user, workspace, "BOARD", goneBoard);
        mute(user, workspace, "WORKSPACE", workspace);
        mute(former, workspace, "WORKSPACE", workspace);

        jobs.removeOrphans();

        assertThat(jdbc.queryForList("SELECT task_id FROM notification_email_outbox", UUID.class))
                .containsExactlyInAnyOrder(task, archived);
        assertThat(jdbc.queryForList("SELECT target_id FROM notification_mutes WHERE user_id = ?", UUID.class, user))
                .containsExactlyInAnyOrder(task, archived, boardId, workspace);
        assertThat(jdbc.queryForList("SELECT target_id FROM notification_mutes WHERE user_id = ?", UUID.class, former))
                .isEmpty();
    }

    /** A page mixes workspaces and has more targets than one read may carry. One bad answer stops the whole page. */
    @Test
    void aLargePageIsAskedInBatchesAndOneBadBatchRemovesNothing() {
        for (int index = 0; index < 180; index++) queued(user, workspace, UUID.randomUUID(), "DAILY");
        UUID otherWorkspace = UUID.randomUUID();
        for (int index = 0; index < 10; index++) queued(user, otherWorkspace, UUID.randomUUID(), "DAILY");
        boardFault = Fault.PARTIAL;
        jobs.removeOrphans();
        assertThat(count("notification_email_outbox")).isEqualTo(190);
        boardFault = Fault.NONE;
        READS.clear();
        jobs.removeOrphans();
        assertThat(count("notification_email_outbox")).isZero();
        assertThat(READS).containsExactly("task-contexts", "task-contexts", "task-contexts");
    }

    @Test
    void oldRecordsExpireWithoutAskingAnyone() {
        authFault = Fault.DOWN;
        boardFault = Fault.DOWN;
        UUID old = queued(user, workspace, task, "IMMEDIATE");
        UUID recent = queued(user, workspace, task, "IMMEDIATE");
        UUID waiting = queued(user, workspace, task, "IMMEDIATE");
        jdbc.update("UPDATE notification_email_outbox SET status = 'SENT', next_attempt_at = ? WHERE event_id = ?",
                at("2026-11-19T10:00:00Z"), old);
        jdbc.update("UPDATE notification_email_outbox SET status = 'SENT', next_attempt_at = ? WHERE event_id = ?",
                at("2026-12-01T10:00:00Z"), recent);
        jdbc.update("UPDATE notification_email_outbox SET next_attempt_at = ? WHERE event_id = ?",
                at("2026-10-01T10:00:00Z"), waiting);
        jdbc.update("UPDATE notification_receipts SET received_at = ?", at("2026-09-01T10:00:00Z"));
        jobs.retain();
        assertThat(jdbc.queryForList("SELECT event_id FROM notification_email_outbox", UUID.class))
                .containsExactlyInAnyOrder(recent, waiting);
        assertThat(jdbc.queryForList("SELECT event_id FROM notification_receipts", UUID.class))
                .containsExactlyInAnyOrder(recent, waiting);

        for (int days : List.of(89, 91)) {
            jdbc.update("""
                    INSERT INTO notifications(id, event_id, recipient_id, workspace_id, type, title, content, created_at)
                    VALUES (?, ?, ?, ?, 'TASK_ASSIGNED', ?, 'Content', now() - make_interval(days => ?))
                    """, UUID.randomUUID(), UUID.randomUUID(), user, workspace, "Item " + days, days);
        }
        jobs.purgeInbox();
        assertThat(jdbc.queryForList("SELECT title FROM notifications", String.class)).containsExactly("Item 89");
    }

    // Jobs -------------------------------------------------------------------------------------------------------

    @Test
    void theFiveJobsAreRegisteredOnceOnTheirOwnBoundedThreads() {
        assertThat(jobs.registered()).containsExactly("ChatWebhookCleanup.retain", "NotificationCleanup.purge", "NotificationDeviceCleanup.purgeRevoked",
                "NotificationEmailCleanup.removeOrphans", "NotificationEmailCleanup.retain",
                "NotificationEmailScheduler.dispatch", "NotificationEmailScheduler.scheduleDigests");
        var pool = service.getBean("notificationEmailExecutor",
                org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor.class);
        assertThat(pool.getMaxPoolSize()).isEqualTo(3);
        assertThat(pool.getQueueCapacity()).isZero();
        var timer = service.getBean(org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler.class);
        assertThat(timer.getScheduledThreadPoolExecutor().getCorePoolSize())
                .as("a slow cleanup must not hold the email timer").isEqualTo(2);
    }

    // Fixtures ---------------------------------------------------------------------------------------------------

    private static ConfigurableApplicationContext start() {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", "notification", "server.port", 0,
                "management.server.port", 0, "spring.main.banner-mode", "off"));
        app.addInitializers(ctx -> {
            var beans = ctx.getBeanFactory();
            beans.registerSingleton("ready", (java.util.function.BooleanSupplier) () -> true);
            beans.registerSingleton("onShutdown", (Runnable) () -> { });
            beans.registerSingleton("splitMeters", new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            beans.registerSingleton("notificationClock", new Clock() {
                @Override public ZoneId getZone() { return ZoneOffset.UTC; }
                @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
                @Override public Instant instant() { return NOW.get(); }
            });
            NotificationApplication.registerRest(pool, beans);
        });
        // The timers stay registered but do not fire again. Every test runs the jobs itself.
        return app.run("--devflow.split.internal-secret-file=" + keyFile, "--devflow.split.auth-url=http://127.0.0.1:1",
                "--devflow.split.auth-reads-url=http://127.0.0.1:" + auth.getAddress().getPort(),
                "--devflow.split.board-reads-url=http://127.0.0.1:" + board.getAddress().getPort(),
                "--devflow.verification.frontend-base-url=" + ORIGIN,
                "--devflow.notification.mail.host=localhost", "--devflow.notification.mail.port=" + SMTP.port(),
                "--devflow.notification.mail.starttls=false",
                "--devflow.notification.email.poll-ms=86400000", "--devflow.notification.email.digest-poll-ms=86400000",
                "--devflow.notification.email.retention-cron=0 0 0 29 2 *",
                "--devflow.notification.email.orphan-cleanup-cron=0 0 0 29 2 *",
                "--devflow.notification.cleanup-cron=0 0 0 29 2 *");
    }

    private static HttpServer owner(String name, Function<String[], String> answers) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        ScopedReads.registerHandler(server, name, KEY, path -> {
            READS.add(path[4]);
            noteOpenTransactions(path[4]);
            var fault = name.equals("auth") ? authFault : boardFault;
            if (fault == Fault.DOWN) throw new IllegalStateException(name + " is down");
            if (fault == Fault.SLOW) pause(3000);
            String answer = answers.apply(path);
            return switch (fault) {
                case GARBAGE -> answer.isEmpty() || path[4].equals("email") ? "?" : answer.replaceAll("(?m)(:[^:]*)?$", ":maybe");
                case PARTIAL -> answer.contains("\n") ? answer.substring(0, answer.lastIndexOf('\n'))
                        : path[4].equals("email") ? "not an address" : "";
                case EMPTY -> "";
                default -> answer;
            };
        });
        server.start();
        return server;
    }

    private static String perId(String[] path, Function<UUID, String> answer) {
        return Arrays.stream(path[6].split(",")).map(id -> id + ":" + answer.apply(UUID.fromString(id)))
                .collect(Collectors.joining("\n"));
    }

    private static String active(UUID task, String none) {
        return KNOWN_TASKS.containsKey(task) && !ARCHIVED_TASKS.contains(task) ? KNOWN_TASKS.get(task).toString() : none;
    }

    private static void noteOpenTransactions(String during) {
        Long open = jdbc.queryForObject("""
                SELECT count(*) FROM pg_stat_activity
                WHERE datname = current_database() AND pid <> pg_backend_pid() AND state LIKE 'idle in transaction%'
                """, Long.class);
        if (open != 0) OPEN_TRANSACTIONS.add(during);
    }

    private static io.devflow.split.notification.NotificationScopedReadGateway gateway() {
        return NotificationApplication.scopedGateway(new ScopedReads("notification", KEY,
                owner -> "http://127.0.0.1:" + ("auth".equals(owner) ? auth : board).getAddress().getPort()));
    }

    /** The live consumer, as {@link NotificationApplication} builds it. */
    private static NotificationSplitConsumer consumer() {
        return new NotificationSplitConsumer(data, new JdbcSplitTransportStore(data, null), gateway(),
                (type, recipient, board, item) -> { }, (recipient, stored) -> { });
    }

    private SplitEventEnvelope mentioned(long sequence) throws Exception {
        return event("task.commented", sequence, Map.of("taskId", task, "commentId", UUID.randomUUID(),
                "taskKey", "T-042", "actorId", actor, "mentionedUserIds", List.of(user)));
    }

    private SplitEventEnvelope assigned(long sequence) throws Exception {
        ASSIGNEE.set(user.toString());
        return event("task.assigned", sequence, Map.of("taskId", task, "assigneeId", user));
    }

    private SplitEventEnvelope event(String type, long sequence, Map<String, ?> payload) throws Exception {
        return new SplitEventEnvelope(UUID.randomUUID(), type, 1, START, UUID.randomUUID(), UUID.randomUUID(), workspace,
                task, "board", "notification", sequence, JSON.writeValueAsString(payload));
    }

    private static long nextSequence() {
        return 1 + jdbc.queryForObject("SELECT coalesce(max(last_sequence), 0) FROM split_transport_cursors WHERE producer = 'board'",
                Long.class);
    }

    private static void channel(UUID user, String category, boolean inApp, String email) {
        jdbc.update("INSERT INTO notification_preferences(user_id, email_language) VALUES (?, 'en') ON CONFLICT DO NOTHING", user);
        jdbc.update("INSERT INTO notification_channels(user_id, category, in_app, email_mode) VALUES (?, ?, ?, ?)",
                user, category, inApp, email);
    }

    /** Wants a digest of mentions at 08:00 UTC, first on 21 December. */
    private static void daily(UUID user) {
        channel(user, "MENTION", true, "DAILY");
        jdbc.update("UPDATE notification_preferences SET digest_cutoff_at = ?, next_due_at = ? WHERE user_id = ?",
                at("2026-12-20T00:00:00Z"), at("2026-12-21T08:00:00Z"), user);
    }

    private static void mute(UUID user, UUID workspace, String scope, UUID target) {
        jdbc.update("INSERT INTO notification_mutes(user_id, workspace_id, scope, target_id) VALUES (?, ?, ?, ?)",
                user, workspace, scope, target);
    }

    private static UUID queued(UUID user, UUID workspace, UUID task, String mode) {
        UUID event = UUID.randomUUID();
        jdbc.update("INSERT INTO notification_receipts(event_id, recipient_id) VALUES (?, ?)", event, user);
        jdbc.update("""
                INSERT INTO notification_email_outbox(event_id, recipient_id, workspace_id, board_id, task_id,
                  category, mode, occurred_at, received_at, correlation_id)
                VALUES (?, ?, ?, ?, ?, 'MENTION', ?, ?, ?, ?)
                """, event, user, workspace, UUID.randomUUID(), task, mode, at(START.toString()), at(START.toString()),
                UUID.randomUUID());
        return event;
    }

    private static java.time.OffsetDateTime at(String instant) {
        return Instant.parse(instant).atOffset(ZoneOffset.UTC);
    }

    private static List<String> statuses() {
        return jdbc.queryForList("SELECT status FROM notification_email_outbox", String.class);
    }

    private static long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }
}
