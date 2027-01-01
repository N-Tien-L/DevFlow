package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Reason;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.ReasonCode;
import io.devflow.notification.api.NotificationDetails;
import io.devflow.notification.api.NotificationResponse;
import io.devflow.notification.internal.NotificationRepository;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.ReplayAuthorization;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.notification.NotificationSplitConsumer;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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

/** {@code risk.deadline_flagged} in the split Notification service, with signed reads of Board and Auth. */
class DeadlineAlertIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-12-28T04:00:00Z");
    private static final Instant DUE = Instant.parse("2026-12-28T20:15:30.123456Z");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] KEY = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("devflow_notification");
    private static final Set<UUID> MEMBERS = ConcurrentHashMap.newKeySet();
    private static volatile String deadline;
    private static volatile String activeBoard;
    private static volatile List<UUID> assignees;
    private static volatile List<UUID> watchers;
    private static volatile String fault = "";
    private static JdbcTemplate jdbc;
    private static DriverManagerDataSource data;
    private static HttpServer auth;
    private static HttpServer board;

    private final UUID workspace = UUID.randomUUID();
    private final UUID boardId = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID assignee = UUID.randomUUID();
    private final UUID second = UUID.randomUUID();
    private final UUID watcher = UUID.randomUUID();
    private final List<Severity> phone = new ArrayList<>();
    private final List<NotificationResponse> pages = new ArrayList<>();
    private JdbcSplitTransportStore store;
    private long sequence;

    @BeforeAll
    static void start() throws Exception {
        POSTGRES.start();
        data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        Database.configureFlyway(data, "classpath:db/migration").migrate();
        auth = owner("auth", path -> switch (path[4]) {
            case "members" -> Arrays.stream(path[6].split(","))
                    .map(id -> id + ":" + MEMBERS.contains(UUID.fromString(id))).collect(Collectors.joining("\n"));
            default -> throw new IllegalArgumentException();
        });
        board = owner("board", path -> switch (path[4]) {
            case "task-deadline" -> deadline;
            case "task-context" -> activeBoard;
            case "assignees" -> lines(assignees);
            case "watchers" -> lines(watchers);
            default -> throw new IllegalArgumentException();
        });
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
                         notification_preferences, notification_email_outbox, split_transport_receipts,
                         split_transport_cursors, split_transport_quarantine, split_transport_parked,
                         split_transport_consumer_retries, split_transport_replay_audit CASCADE
                """);
        store = new JdbcSplitTransportStore(data, "replay-token");
        MEMBERS.clear();
        MEMBERS.addAll(List.of(assignee, second, watcher));
        deadline = assignee + "/" + DUE;
        activeBoard = boardId.toString();
        assignees = List.of(assignee, second);
        watchers = List.of(watcher, assignee);
        fault = "";
    }

    @Test
    void assigneesAndWatchersGetTheTextOfTheMonolithOnce() throws Exception {
        var event = flagged("HIGH", assignee, DUE);

        assertThat(consume(event)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);

        assertThat(recipients()).containsExactlyInAnyOrder(assignee, second, watcher);
        assertThat(jdbc.queryForList("SELECT DISTINCT type, title, content, reference_id, workspace_id FROM notifications"))
                .containsExactly(Map.of("type", "risk.deadline_flagged", "title", "Deadline at risk",
                        "content", "Your task has a deadline risk. Open the task to review it.",
                        "reference_id", task, "workspace_id", workspace));
        assertThat(pages).hasSize(3).allMatch(item -> item.type().equals("risk.deadline_flagged"));
        assertThat(phone).containsExactly(Severity.HIGH, Severity.HIGH, Severity.HIGH);

        assertThat(consume(event)).isEqualTo(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
        assertThat(recipients()).hasSize(3);
        assertThat(pages).hasSize(3);

        // A worse severity is another alert.
        jdbc.execute("TRUNCATE notifications");
        consume(flagged("LOW", assignee, DUE));
        assertThat(recipients()).hasSize(3);
        assertThat(phone).endsWith(Severity.LOW);
    }

    @ParameterizedTest
    @ValueSource(strings = {"finished, archived or unassigned", "another assignee", "another due date", "archived since",
            "everybody left"})
    void anAlertThatNoLongerFitsItsTaskReachesNobody(String change) throws Exception {
        switch (change) {
            case "another assignee" -> deadline = second + "/" + DUE;
            case "another due date" -> deadline = assignee + "/" + DUE.plusSeconds(86_400);
            case "archived since" -> activeBoard = "";
            case "everybody left" -> MEMBERS.clear();
            default -> deadline = "";
        }
        emails(assignee);

        assertThat(consume(flagged("HIGH", assignee, DUE))).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);

        assertThat(recipients()).isEmpty();
        assertThat(count("notification_receipts") + count("notification_email_outbox")).isZero();
        assertThat(phone).isEmpty();
        assertThat(pages).isEmpty();
    }

    @Test
    void whoeverLeftTheWorkspaceGetsNothingAndTheOthersStillDo() throws Exception {
        MEMBERS.remove(assignee);
        emails(assignee);

        consume(flagged("MEDIUM", assignee, DUE));

        assertThat(recipients()).containsExactlyInAnyOrder(second, watcher);
        assertThat(count("notification_email_outbox")).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"board down", "auth down", "garbage", "half", "no date"})
    void withoutAUsableAnswerNothingIsStoredAndTheEventComesAgain(String broken) throws Exception {
        String good = deadline;
        switch (broken) {
            case "garbage" -> deadline = "maybe";
            case "half" -> deadline = assignee + "/";
            case "no date" -> deadline = assignee + "/tomorrow";
            default -> fault = broken.substring(0, broken.indexOf(' '));
        }
        var event = flagged("HIGH", assignee, DUE);
        assertThatThrownBy(() -> consume(event)).isInstanceOf(RuntimeException.class);
        assertThat(count("notifications") + count("notification_receipts") + count("split_transport_receipts")).isZero();

        deadline = good;
        fault = "";
        assertThat(consume(event)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(recipients()).hasSize(3);
    }

    @Test
    void theSettingsForDeadlineAlertsDecideAboutInboxAndEmail() throws Exception {
        emails(assignee);
        channel(second, false, "OFF");
        jdbc.update("INSERT INTO notification_mutes (user_id, workspace_id, scope, target_id) VALUES (?, ?, 'TASK', ?)",
                watcher, workspace, task);

        consume(flagged("HIGH", assignee, DUE));

        assertThat(recipients()).containsExactly(assignee);
        assertThat(jdbc.queryForMap("SELECT recipient_id, category, mode FROM notification_email_outbox"))
                .containsEntry("recipient_id", assignee).containsEntry("category", "DEADLINE_RISK")
                .containsEntry("mode", "IMMEDIATE");
    }

    @Test
    void theReasonsAreKeptWithTheAlertAndAnEventWithoutThemStillCounts() throws Exception {
        var event = reasons("[{\"code\":\"NOT_STARTED\",\"hours\":16},{\"code\":\"BLOCKED\",\"hours\":16}]");

        assertThat(consume(event)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);

        var expected = NotificationDetails.of(List.of(new Reason(ReasonCode.NOT_STARTED, 16),
                new Reason(ReasonCode.BLOCKED, 16)));
        assertThat(pages).hasSize(3).allMatch(item -> expected.equals(item.details()));
        assertThat(new NotificationRepository(jdbc).list(assignee, 0, 10)).singleElement()
                .satisfies(item -> assertThat(item.details()).isEqualTo(expected));

        consume(flagged("HIGH", assignee, DUE));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE details IS NULL", Integer.class))
                .isEqualTo(3);
        assertThat(pages.getLast().details()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "{}", "null", "\"BLOCKED\"", "[\"BLOCKED\"]", "[{\"code\":\"BLOCKED\"}]",
            "[{\"code\":\"SOMEDAY\",\"hours\":1}]", "[{\"code\":\"BLOCKED\",\"hours\":-1}]",
            "[{\"code\":\"BLOCKED\",\"hours\":100000}]", "[{\"code\":\"BLOCKED\",\"hours\":1.5}]",
            "[{\"code\":\"BLOCKED\",\"hours\":1,\"title\":\"private\"}]",
            "[{\"code\":\"BLOCKED\",\"hours\":1},{\"code\":\"BLOCKED\",\"hours\":1}]"})
    void brokenReasonsAreKeptForAnOperator(String broken) throws Exception {
        assertThat(consume(reasons(broken))).isEqualTo(ConsumerDeliveryOutcome.QUARANTINED);
        assertThat(count("notifications")).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"another task", "no assignee", "short assignee", "no due date", "bad due date", "URGENT",
            "markup", "link", "long", "extra"})
    void aBrokenEventIsKeptForAnOperator(String broken) throws Exception {
        var payload = payload("HIGH", assignee, DUE);
        switch (broken) {
            case "another task" -> payload.put("taskId", UUID.randomUUID().toString());
            case "no assignee" -> payload.remove("assigneeId");
            case "short assignee" -> payload.put("assigneeId", "1-1-1-1-1");
            case "no due date" -> payload.remove("dueDate");
            case "bad due date" -> payload.put("dueDate", "tomorrow");
            case "URGENT" -> payload.put("severity", "URGENT");
            case "markup" -> payload.put("reason", "<b>Due</b>");
            case "link" -> payload.put("reason", "Due at https://evil.example");
            case "long" -> payload.put("reason", "a".repeat(161));
            default -> payload.put("title", "private");
        }
        assertThat(consume(event(payload))).isEqualTo(ConsumerDeliveryOutcome.QUARANTINED);
        assertThat(count("notifications")).isZero();
        assertThat(jdbc.queryForList("SELECT reason FROM split_transport_quarantine", String.class))
                .containsExactly(broken.equals("another task") ? "INVALID_OR_MISMATCHED_TASK_ID"
                        : "INVALID_DEADLINE_RISK_PAYLOAD");
    }

    @Test
    void anOperatorReplayChecksTheTaskAgain() throws Exception {
        var stale = flagged("HIGH", assignee, DUE);
        store.quarantine("notification", stale, "CONSUMER_RETRY_EXHAUSTED", 5, NOW);
        deadline = "";
        var consumer = consumer();
        assertThat(store.replayThrough("notification", stale.eventId(), new ReplayAuthorization("operator",
                "replay-token", "backlog", UUID.randomUUID(), NOW), NOW, consumer::consume).replayed()).isTrue();
        assertThat(recipients()).isEmpty();
    }

    private ConsumerDeliveryOutcome consume(SplitEventEnvelope event) throws Exception {
        return consumer().consume(event, NOW);
    }

    private NotificationSplitConsumer consumer() {
        var reads = new ScopedReads("notification", KEY,
                owner -> "http://127.0.0.1:" + ("auth".equals(owner) ? auth : board).getAddress().getPort());
        return new NotificationSplitConsumer(data, store, NotificationApplication.scopedGateway(reads),
                new NotificationSplitConsumer.AlertPush() {
                    @Override
                    public void push(String type, UUID recipient, UUID on, NotificationResponse item) {
                        throw new AssertionError("A deadline alert has a severity");
                    }

                    @Override
                    public void push(String type, UUID recipient, UUID on, NotificationResponse item, Severity severity) {
                        assertThat(type).isEqualTo("risk.deadline_flagged");
                        assertThat(on).isEqualTo(boardId);
                        phone.add(severity);
                    }
                }, (recipient, stored) -> pages.add(stored));
    }

    private SplitEventEnvelope flagged(String severity, UUID owes, Instant due) throws Exception {
        return event(payload(severity, owes, due));
    }

    private Map<String, String> payload(String severity, UUID owes, Instant due) {
        return new LinkedHashMap<>(Map.of("taskId", task.toString(), "assigneeId", owes.toString(), "dueDate",
                due.toString(), "severity", severity, "reason", "Due in 16 hours and not started"));
    }

    private SplitEventEnvelope reasons(String list) throws Exception {
        var payload = new LinkedHashMap<String, Object>(payload("HIGH", assignee, DUE));
        payload.put("reasons", JSON.readTree(list));
        return event(payload);
    }

    private SplitEventEnvelope event(Map<String, ?> payload) throws Exception {
        return new SplitEventEnvelope(UUID.randomUUID(), "risk.deadline_flagged", 1, NOW, UUID.randomUUID(),
                UUID.randomUUID(), workspace, task, "ai", "notification", ++sequence, JSON.writeValueAsString(payload));
    }

    private static void emails(UUID user) {
        channel(user, true, "IMMEDIATE");
    }

    private static void channel(UUID user, boolean inApp, String email) {
        jdbc.update("INSERT INTO notification_preferences (user_id) VALUES (?)", user);
        jdbc.update("INSERT INTO notification_channels (user_id, category, in_app, email_mode)"
                + " VALUES (?, 'DEADLINE_RISK', ?, ?)", user, inApp, email);
    }

    private static List<UUID> recipients() {
        return jdbc.queryForList("SELECT recipient_id FROM notifications", UUID.class);
    }

    private static int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private static String lines(List<UUID> users) {
        return users.stream().map(UUID::toString).collect(Collectors.joining("\n"));
    }

    private static HttpServer owner(String name, Function<String[], String> answers) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        ScopedReads.registerHandler(server, name, KEY, path -> {
            if (fault.equals(name)) throw new IllegalStateException(name + " is down");
            return answers.apply(path);
        });
        server.start();
        return server;
    }
}
