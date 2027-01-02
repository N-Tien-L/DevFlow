package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.ReasonCode;
import io.devflow.notification.api.NotificationResponse;
import io.devflow.notification.internal.DeadlineDigest;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.notification.NotificationErasure;
import io.devflow.split.notification.NotificationSplitConsumer;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** MEDIUM and LOW deadline alerts wait for the digest time of their recipient, and are checked again before it. */
class DeadlineDigestIntegrationTest {
    /** 17:00 in Vietnam, the zone of this installation. */
    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");
    private static final Instant MORNING = Instant.parse("2026-12-29T02:00:00Z");
    private static final Instant DUE = Instant.parse("2026-12-30T20:15:30.123456Z");
    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] KEY = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("devflow_notification");
    /** "workspace/user" of every membership, and the open tasks of Board by ID. */
    private static final Set<String> MEMBERS = ConcurrentHashMap.newKeySet();
    private static final Map<UUID, Task> TASKS = new ConcurrentHashMap<>();
    private static final List<String> READS = Collections.synchronizedList(new ArrayList<>());
    private static volatile String fault = "";
    private static JdbcTemplate jdbc;
    private static DriverManagerDataSource data;
    private static HttpServer auth;
    private static HttpServer board;

    private record Task(UUID workspace, String key, Instant due, List<UUID> assignees, List<UUID> watchers) {
    }

    private final UUID workspace = UUID.randomUUID();
    private final UUID person = UUID.randomUUID();
    private final List<NotificationResponse> announced = Collections.synchronizedList(new ArrayList<>());
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final Map<UUID, Long> sequences = new ConcurrentHashMap<>();

    @BeforeAll
    static void start() throws Exception {
        POSTGRES.start();
        data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        Database.configureFlyway(data, "classpath:db/migration").migrate();
        auth = owner("auth", path -> Arrays.stream(path[6].split(","))
                .map(id -> id + ":" + MEMBERS.contains(path[5] + "/" + id)).collect(Collectors.joining("\n")));
        board = owner("board", DeadlineDigestIntegrationTest::board);
    }

    private static String board(String[] path) {
        if ("task-deadlines".equals(path[4])) {
            var rows = JSON.createArrayNode();
            Arrays.stream(path[6].split(",")).map(UUID::fromString).filter(TASKS::containsKey).forEach(id -> {
                var task = TASKS.get(id);
                if (!task.workspace().toString().equals(path[5])) return;
                var row = rows.addObject().put("taskId", id.toString()).put("boardId", UUID.randomUUID().toString())
                        .put("dueAt", task.due().toString()).put("taskKey", task.key()).put("title", "Task " + task.key());
                row.set("assigneeIds", JSON.valueToTree(task.assignees()));
                row.set("watcherIds", JSON.valueToTree(task.watchers()));
            });
            return rows.toString();
        }
        var task = TASKS.get(UUID.fromString(path[6]));
        return switch (path[4]) {
            case "task-deadline" -> task.assignees().getFirst() + "/" + task.due();
            case "task-context" -> UUID.randomUUID().toString();
            case "assignees" -> lines(task.assignees());
            case "watchers" -> lines(task.watchers());
            default -> throw new IllegalArgumentException();
        };
    }

    @AfterAll
    static void stop() {
        auth.stop(0);
        board.stop(0);
        POSTGRES.close();
    }

    @BeforeEach
    void reset() {
        jdbc.execute("""
                TRUNCATE notifications, notification_receipts, notification_channels, notification_mutes,
                         notification_preferences, deadline_risk_pending, split_transport_receipts,
                         split_transport_cursors, split_transport_parked, split_erased_workspaces CASCADE
                """);
        MEMBERS.clear();
        TASKS.clear();
        READS.clear();
        fault = "";
        MEMBERS.add(workspace + "/" + person);
    }

    @Test
    void whatWaitsIsSentOnceAtNineInTheZoneOfTheInstallation() throws Exception {
        UUID first = task("T-001");
        UUID second = task("T-002");
        flag(first, "MEDIUM");
        flag(second, "LOW");
        assertThat(types()).isEmpty();
        assertThat(pending()).isEqualTo(2);

        digest().run(MORNING.minusSeconds(1));
        assertThat(types()).isEmpty();
        digest().run(MORNING);
        digest().run(MORNING.plusSeconds(60));

        assertThat(types()).containsExactly("risk.deadline_digest");
        assertThat(announced).singleElement().satisfies(alert -> {
            assertThat(alert.content()).isEqualTo("2 of your tasks have a deadline risk: T-001, T-002.");
            assertThat(alert.workspaceId()).isEqualTo(workspace);
            assertThat(alert.details().tasks()).extracting(task -> task.id()).containsExactlyInAnyOrder(first, second);
            assertThat(alert.details().tasks()).allSatisfy(task -> {
                assertThat(task.title()).isEqualTo("Task " + task.key());
                assertThat(task.reasons()).singleElement().satisfies(reason -> {
                    assertThat(reason.code()).isEqualTo(ReasonCode.NOT_FINISHED);
                    assertThat(reason.hours()).isEqualTo(42);
                });
            });
        });
        assertThat(pending()).isZero();
        assertThat(counted("sent")).isEqualTo(1);
    }

    @Test
    void everybodyGetsItAtTheirOwnTime() throws Exception {
        UUID early = UUID.randomUUID();
        MEMBERS.add(workspace + "/" + early);
        jdbc.update("INSERT INTO notification_preferences (user_id, version, zone_id, digest_time)"
                + " VALUES (?, 1, 'America/New_York', '07:30')", early);
        // Version 0 was never saved by its owner, so it is no preference.
        jdbc.update("INSERT INTO notification_preferences (user_id, version, zone_id, digest_time)"
                + " VALUES (?, 0, 'UTC', '08:00')", person);
        UUID task = task("T-001", List.of(person, early), List.of());
        flag(task, "MEDIUM");

        // 07:30 in New York is 12:30 UTC of the same day.
        digest().run(Instant.parse("2026-12-28T12:29:59Z"));
        assertThat(recipients()).isEmpty();
        digest().run(Instant.parse("2026-12-28T12:30:00Z"));
        assertThat(recipients()).containsExactly(early);
        digest().run(MORNING);
        assertThat(recipients()).containsExactlyInAnyOrder(early, person);
    }

    @Test
    void aHighAlertIsSentAtOnceAndRemovesTheWaitingOne() throws Exception {
        UUID task = task("T-001");
        flag(task, "MEDIUM");
        flag(task, "HIGH");

        assertThat(types()).containsExactly("risk.deadline_flagged");
        assertThat(pending()).isZero();
        digest().run(MORNING);
        assertThat(types()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"done", "reassigned", "new date", "left", "muted", "off", "erased"})
    void whatIsNoLongerTrueIsLeftOut(String change) throws Exception {
        UUID task = task("T-001");
        flag(task, "MEDIUM");
        switch (change) {
            case "done" -> TASKS.remove(task);
            case "reassigned" -> TASKS.put(task, new Task(workspace, "T-001", DUE, List.of(UUID.randomUUID()),
                    List.of(person)));
            case "new date" -> TASKS.put(task, new Task(workspace, "T-001", DUE.plusSeconds(1), List.of(person), List.of()));
            case "left" -> MEMBERS.clear();
            case "muted" -> jdbc.update("INSERT INTO notification_mutes (user_id, workspace_id, scope, target_id)"
                    + " VALUES (?, ?, 'TASK', ?)", person, workspace, task);
            case "off" -> {
                jdbc.update("INSERT INTO notification_preferences (user_id) VALUES (?)", person);
                jdbc.update("INSERT INTO notification_channels (user_id, category, in_app, email_mode)"
                        + " VALUES (?, 'DEADLINE_RISK', false, 'OFF')", person);
            }
            default -> jdbc.update("INSERT INTO split_erased_workspaces (workspace_id) VALUES (?)", workspace);
        }

        digest().run(MORNING);

        assertThat(types()).isEmpty();
        assertThat(announced).isEmpty();
        assertThat(pending()).isZero();
        assertThat(counted("dropped")).isEqualTo(1);
        // Board says nothing about a workspace to somebody who left it.
        assertThat(READS.stream().anyMatch(read -> read.startsWith("task-deadlines/"))).isEqualTo(!change.equals("left"));
    }

    @Test
    void whatIsStillTrueIsSentWithoutTheRest() throws Exception {
        UUID gone = task("T-001");
        UUID kept = task("T-002");
        flag(gone, "MEDIUM");
        flag(kept, "MEDIUM");
        TASKS.remove(gone);

        digest().run(MORNING);

        assertThat(announced).singleElement().satisfies(alert -> assertThat(alert.content())
                .isEqualTo("1 of your tasks has a deadline risk: T-002."));
    }

    @Test
    void aWatcherGetsTheDigestWhileWatching() throws Exception {
        UUID watcher = UUID.randomUUID();
        MEMBERS.add(workspace + "/" + watcher);
        flag(task("T-001", List.of(person), List.of(watcher)), "LOW");
        digest().run(MORNING);
        assertThat(recipients()).containsExactlyInAnyOrder(person, watcher);
    }

    @ParameterizedTest
    @ValueSource(strings = {"board", "auth"})
    void withoutAnAnswerTheRowsStayUntilTheyAreThreeDaysOld(String owner) throws Exception {
        flag(task("T-001"), "MEDIUM");
        fault = owner;
        digest().run(MORNING);
        assertThat(types()).isEmpty();
        assertThat(pending()).isOne();
        assertThat(counted("error")).isEqualTo(1);

        digest().run(NOW.plus(Duration.ofDays(3)));
        assertThat(pending()).isOne();
        fault = "";
        digest().run(NOW.plus(Duration.ofDays(3)));
        assertThat(types()).containsExactly("risk.deadline_digest");

        flag(task("T-002"), "MEDIUM");
        fault = owner;
        digest().run(NOW.plus(Duration.ofDays(3)).plusSeconds(1));
        assertThat(pending()).isZero();
        assertThat(counted("expired")).isEqualTo(1);
    }

    @Test
    void anAlertThatMissedItsDayWaitsForTheTimeOfTheNextAndNotForMidnight() throws Exception {
        flag(task("T-001"), "MEDIUM");
        fault = "board";
        digest().run(MORNING);
        fault = "";

        // 00:05 in Vietnam.
        digest().run(Instant.parse("2026-12-29T17:05:00Z"));
        assertThat(types()).isEmpty();
        flag(task("T-002"), "MEDIUM");
        digest().run(MORNING.plus(Duration.ofDays(1)));

        assertThat(announced).singleElement().satisfies(alert ->
                assertThat(alert.content()).isEqualTo("2 of your tasks have a deadline risk: T-001, T-002."));
    }

    @Test
    void twoWorkersSendOneAlert() throws Exception {
        for (int i = 0; i < 20; i++) {
            UUID somebody = UUID.randomUUID();
            MEMBERS.add(workspace + "/" + somebody);
            flag(task("T-0" + (10 + i), List.of(somebody), List.of()), "MEDIUM");
        }
        CompletableFuture.allOf(CompletableFuture.runAsync(() -> digest().run(MORNING)),
                CompletableFuture.runAsync(() -> digest().run(MORNING))).join();
        digest().run(MORNING);

        assertThat(recipients()).hasSize(20).doesNotHaveDuplicates();
        assertThat(announced).hasSize(20);
        assertThat(pending()).isZero();
    }

    @Test
    void elevenTasksNameTenAndTheTotal() throws Exception {
        for (int i = 1; i <= 11; i++) flag(task("T-%03d".formatted(i)), "LOW");
        digest().run(MORNING);
        assertThat(announced).singleElement().satisfies(alert -> {
            assertThat(alert.details().tasks()).hasSize(10);
            assertThat(alert.details().total()).isEqualTo(11);
            assertThat(alert.content()).startsWith("11 of your tasks have a deadline risk: ").endsWith(" and 1 more.");
        });
    }

    @Test
    void anErasedWorkspaceTakesTheAlertThatNamesIt() throws Exception {
        UUID other = UUID.randomUUID();
        MEMBERS.add(other + "/" + person);
        flag(task("T-001"), "LOW");
        UUID there = UUID.randomUUID();
        TASKS.put(there, new Task(other, "T-001", DUE, List.of(person), List.of()));
        flag(other, there, "LOW");
        digest().run(MORNING);
        assertThat(announced).singleElement().satisfies(alert -> assertThat(alert.workspaceId()).isNull());

        NotificationErasure.eraseWorkspace(data, UUID.randomUUID());
        assertThat(types()).hasSize(1);
        NotificationErasure.eraseWorkspace(data, other);
        assertThat(types()).isEmpty();
    }

    private DeadlineDigest digest() {
        return NotificationApplication.deadlineDigest(data, NotificationApplication.scopedGateway(reads()),
                (recipient, alert) -> announced.add(alert), VIETNAM, metrics);
    }

    private static ScopedReads reads() {
        return new ScopedReads("notification", KEY,
                owner -> "http://127.0.0.1:" + ("auth".equals(owner) ? auth : board).getAddress().getPort());
    }

    private UUID task(String key) {
        return task(key, List.of(person), List.of());
    }

    private UUID task(String key, List<UUID> assignees, List<UUID> watchers) {
        UUID id = UUID.randomUUID();
        TASKS.put(id, new Task(workspace, key, DUE, assignees, watchers));
        return id;
    }

    private void flag(UUID task, String severity) throws Exception {
        flag(workspace, task, severity);
    }

    private void flag(UUID in, UUID task, String severity) throws Exception {
        var payload = new LinkedHashMap<String, Object>(Map.of("taskId", task.toString(), "assigneeId",
                TASKS.get(task).assignees().getFirst().toString(), "dueDate", DUE.toString(), "severity", severity,
                "reason", "Due in 58 hours and not finished",
                "reasons", List.of(Map.of("code", "NOT_FINISHED", "hours", 58))));
        var event = new SplitEventEnvelope(UUID.randomUUID(), "risk.deadline_flagged", 1, NOW, UUID.randomUUID(),
                UUID.randomUUID(), in, task, "ai", "notification", sequences.merge(task, 1L, Long::sum), JSON.writeValueAsString(payload));
        var consumer = new NotificationSplitConsumer(data, new JdbcSplitTransportStore(data, "replay-token"),
                NotificationApplication.scopedGateway(reads()), (type, recipient, on, item) -> { },
                (recipient, stored) -> { }).collectingDeadlines();
        assertThat(consumer.consume(event, NOW)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
    }

    private static List<String> types() {
        return jdbc.queryForList("SELECT type FROM notifications", String.class);
    }

    private static List<UUID> recipients() {
        return jdbc.queryForList("SELECT recipient_id FROM notifications", UUID.class);
    }

    private static int pending() {
        return jdbc.queryForObject("SELECT count(*) FROM deadline_risk_pending", Integer.class);
    }

    private double counted(String result) {
        var counter = metrics.find("devflow.notification.deadline_digest").tag("result", result).counter();
        return counter == null ? 0 : counter.count();
    }

    private static String lines(List<UUID> users) {
        return users.stream().map(UUID::toString).collect(Collectors.joining("\n"));
    }

    private static HttpServer owner(String name, Function<String[], String> answers) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        ScopedReads.registerHandler(server, name, KEY, path -> {
            READS.add(String.join("/", Arrays.asList(path).subList(4, path.length)));
            if (fault.equals(name)) throw new IllegalStateException(name + " is down");
            return answers.apply(path);
        });
        server.start();
        return server;
    }
}
