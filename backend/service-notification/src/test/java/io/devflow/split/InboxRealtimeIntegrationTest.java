package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.notification.NotificationOfflineReplayCommand;
import io.devflow.split.notification.AssigneeOnlyReads;
import io.devflow.split.notification.NotificationScopedReadGateway;
import io.devflow.split.notification.NotificationSplitConsumer;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** The inbox frame of the monolith, sent by the consumer that the running service uses to a stub gateway. */
class InboxRealtimeIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
    private static final Instant NOW = Instant.parse("2026-12-28T04:00:00.123456Z");
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("devflow_notification");
    private static DriverManagerDataSource data;
    private static JdbcTemplate jdbc;

    private final UUID workspace = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private final UUID outsider = UUID.randomUUID();
    private final List<Frame> frames = new CopyOnWriteArrayList<>();
    private final List<String> phonePushes = new CopyOnWriteArrayList<>();
    private final CountDownLatch release = new CountDownLatch(1);
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private volatile boolean slow;
    private List<UUID> watchers = List.of();
    private HttpServer gateway;
    private RealtimeRelay relay;
    private long sequence;

    private record Frame(UUID recipient, JsonNode item, boolean committed) {}

    @BeforeAll
    static void migrate() {
        POSTGRES.start();
        data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        Database.configureFlyway(data, "classpath:db/migration").migrate();
    }

    @AfterAll
    static void stopDatabase() {
        POSTGRES.close();
    }

    @BeforeEach
    void start() throws IOException {
        gateway = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        gateway.setExecutor(threads);
        gateway.createContext("/relay", this::receive);
        gateway.start();
        relay = relay(gateway.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        release.countDown();
        relay.close();
        gateway.stop(0);
        threads.close();
    }

    @Test
    void eachRecipientGetsTheirOwnStoredItemOnceAfterTheCommit() throws Exception {
        var event = event("task.status_changed");
        assertThat(consumer(alice, bob, outsider).consume(event, NOW)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        await(2);

        assertThat(frames).extracting(Frame::recipient).containsExactlyInAnyOrder(alice, bob);
        assertThat(frames).allMatch(Frame::committed);
        for (var frame : frames) {
            assertThat(frame.item()).isEqualTo(stored(frame.recipient()));
            assertThat(frame.item().path("type").asText()).isEqualTo("task.status_changed");
            assertThat(frame.item().path("eventId").asText()).isEqualTo(event.eventId().toString());
        }

        // The broker delivers again, also to a service that restarted between its commit and the acknowledgement.
        assertThat(consumer(alice, bob, outsider).consume(event, NOW)).isEqualTo(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
        settle();
        assertThat(frames).hasSize(2);
        assertThat(items()).isEqualTo(2);
    }

    @Test
    void aRolledBackEventSendsNothingUntilItsRetryCommits() throws Exception {
        var event = event("task.status_changed");
        jdbc.execute("ALTER TABLE notifications ADD CONSTRAINT second_insert_fails CHECK (recipient_id <> '" + bob + "')");
        try {
            assertThatThrownBy(() -> consumer(alice, bob).consume(event, NOW)).isInstanceOf(SQLException.class);
        } finally {
            jdbc.execute("ALTER TABLE notifications DROP CONSTRAINT second_insert_fails");
        }
        settle();
        assertThat(frames).isEmpty();
        assertThat(items()).isZero();

        consumer(alice, bob).consume(event, NOW);
        await(2);
        assertThat(frames).allMatch(Frame::committed);
    }

    @Test
    void aMuteStopsThePhoneButNotTheOpenPageAndAWithheldItemSendsNothing() throws Exception {
        jdbc.update("INSERT INTO notification_mutes (user_id, workspace_id, scope, target_id) VALUES (?, ?, 'BOARD', ?)",
                alice, workspace, board);
        consumer(alice).consume(event("task.status_changed"), NOW);
        await(1);
        assertThat(phonePushes).isEmpty();
        assertThat(frames.getFirst().item()).isEqualTo(stored(alice));

        assertThat(consumer(alice).consume(event("task.assigned"), NOW)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        settle();
        assertThat(frames).hasSize(1);
        assertThat(items()).isOne();
    }

    @Test
    void aCommentAMentionAndANewWatcherReachTheOpenPageOnceAfterTheCommit() throws Exception {
        UUID carol = UUID.randomUUID();
        watchers = List.of(alice, bob, outsider);
        jdbc.update("INSERT INTO notification_mutes (user_id, workspace_id, scope, target_id) VALUES (?, ?, 'TASK', ?)",
                alice, workspace, task);
        String actor = ",\"actorId\":\"" + carol + "\"";
        var added = event("task.watcher_subscribed", "\"watcherId\":\"" + alice + "\"" + actor);
        assertThat(consumer().consume(added, NOW)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        await(1);
        assertThat(frames.getFirst().recipient()).isEqualTo(alice);
        assertThat(frames.getFirst().item()).isEqualTo(stored(alice));
        assertThat(phonePushes).as("a mute stops the phone, not the open page").isEmpty();

        // Carol wrote it, Bob watches and is mentioned, Alice muted the task and has no channel left for comments.
        watchers = List.of(alice, bob, carol, outsider);
        var commented = event("task.commented", "\"commentId\":\"" + UUID.randomUUID() + "\",\"taskKey\":\"T-007\""
                + actor + ",\"mentionedUserIds\":[\"" + bob + "\",\"" + outsider + "\"]");
        assertThat(consumer(bob).consume(commented, NOW)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        await(2);
        var frame = frames.getLast();
        assertThat(frame.recipient()).isEqualTo(bob);
        assertThat(frame.item()).isEqualTo(stored(bob));
        assertThat(frame.item().path("type").asText()).isEqualTo("task.comment_mentioned");
        assertThat(frames).allMatch(Frame::committed);
        assertThat(phonePushes).containsExactly("You were mentioned in a comment on T-007: Ready for review");

        for (var event : List.of(added, commented)) {
            assertThat(consumer(bob).consume(event, NOW)).isEqualTo(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
        }
        settle();
        assertThat(frames).hasSize(2);
        assertThat(phonePushes).hasSize(1);
        assertThat(items()).isEqualTo(2);
    }

    @Test
    void theOpenPageGetsTheStoredSummaryAndThePhoneTheFixedText() throws Exception {
        UUID pipeline = UUID.randomUUID();
        var summary = new SplitEventEnvelope(UUID.randomUUID(), "ci.failure_summarized", 1, NOW, UUID.randomUUID(),
                pipeline, workspace, pipeline, "ai", "notification", 1,
                "{\"pipelineId\":\"" + pipeline + "\",\"summary\":\"The parser rejected a date.\"}");
        consumer(alice).consume(summary, NOW);
        consumer(alice).consume(new SplitEventEnvelope(CiTaskFailedEvent.idFor(pipeline, task), "ci.task_failed", 1, NOW,
                UUID.randomUUID(), task, workspace, task, "gitci", "notification", 1,
                "{\"taskId\":\"" + task + "\",\"pipelineId\":\"" + pipeline + "\"}"), NOW);
        await(1);
        assertThat(frames.getFirst().item()).isEqualTo(stored(alice));
        assertThat(frames.getFirst().item().path("content").asText()).isEqualTo("The parser rejected a date.");
        assertThat(phonePushes).hasSize(1).allMatch(text -> text.startsWith("A CI run failed"));
    }

    @Test
    void aGatewayThatIsSlowOrDownNeitherDelaysTheConsumerNorLosesAnItem() throws Exception {
        slow = true;
        var consumer = consumer(alice);
        long started = System.nanoTime();
        for (int i = 0; i < 5; i++) {
            assertThat(consumer.consume(event("task.assigned"), NOW)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        }
        // One request alone would wait for more than two seconds.
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
        assertThat(items()).isEqualTo(5);

        int port = gateway.getAddress().getPort();
        relay.close();
        gateway.stop(0);
        relay = relay(port);
        assertThat(consumer(alice).consume(event("task.assigned"), NOW)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        relay.close();
        assertThat(consumer(alice).consume(event("task.assigned"), NOW)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(items()).isEqualTo(7);
        assertThat(phonePushes).hasSize(7);
    }

    @Test
    void anOperatorReplayFillsTheInboxWithoutAFrame(@TempDir Path files) throws Exception {
        var event = event("task.assigned");
        new JdbcSplitTransportStore(data, null).quarantine("notification", event, "CONSUMER_RETRY_EXHAUSTED", 5, NOW);
        Path token = Files.writeString(files.resolve("token"), "operator-token\n");
        assertThat(NotificationOfflineReplayCommand.run(data, reads(alice), token, new String[] {
            "replay", "--event-id", event.eventId().toString(), "--operator", "tester",
            "--reason", "rehearsal", "--token-file", token.toString()})).isZero();
        settle();
        assertThat(items()).isOne();
        assertThat(frames).isEmpty();
    }

    private NotificationSplitConsumer consumer(UUID... assignees) {
        return NotificationApplication.consumer(data, new JdbcSplitTransportStore(data, null), reads(assignees), relay,
                (type, recipient, on, item) -> phonePushes.add(item.content()));
    }

    private NotificationScopedReadGateway reads(UUID... assignees) {
        return new AssigneeOnlyReads() {
            public boolean isWorkspaceMember(UUID in, UUID user) { return workspace.equals(in) && !outsider.equals(user); }
            public List<UUID> currentOrderedAssigneeIds(UUID in, UUID on) { return List.of(assignees); }
            public Optional<UUID> activeBoardId(UUID in, UUID on) { return Optional.of(board); }
            public List<UUID> watcherIds(UUID in, UUID on) { return watchers; }
            public Optional<String> commentExcerpt(UUID in, UUID on, UUID comment) { return Optional.of("Ready for review"); }
            public Optional<UUID> userIdByGitHubId(long githubUserId) { return Optional.empty(); }
        };
    }

    private SplitEventEnvelope event(String type) {
        return event(type, "\"assigneeId\":\"" + alice + "\"");
    }

    private SplitEventEnvelope event(String type, String fields) {
        return new SplitEventEnvelope(UUID.randomUUID(), type, 1, NOW, UUID.randomUUID(), task, workspace, task,
                "board", "notification", ++sequence, "{\"taskId\":\"" + task + "\"," + fields + "}");
    }

    private static RealtimeRelay relay(int port) {
        return new RealtimeRelay("notification", URI.create("http://127.0.0.1:" + port + "/relay"), KEY,
                new SimpleMeterRegistry());
    }

    private void receive(HttpExchange exchange) throws IOException {
        try (exchange) {
            byte[] body = exchange.getRequestBody().readAllBytes();
            boolean signed = RequestSignature.verify(KEY, "notification", "POST", "/relay",
                    name -> exchange.getRequestHeaders().getOrDefault(name, List.of()), body);
            var batch = signed ? RealtimeRelayBatch.decode(body) : null;
            if (batch == null || !RealtimeTarget.NOTIFICATIONS.equals(batch.target().destination())) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            if (slow) release.await(10, TimeUnit.SECONDS);
            for (String message : batch.messages()) {
                var item = JSON.readTree(message);
                // Read on another connection, so only a committed item is visible.
                boolean committed = jdbc.queryForObject("SELECT count(*) FROM notifications WHERE id = ?", Long.class,
                        UUID.fromString(item.path("id").asText())) == 1;
                frames.add(new Frame(batch.target().recipientUserId(), item, committed));
            }
            exchange.sendResponseHeaders(204, -1);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    /** The stored item of a recipient in the shape of the REST list. */
    private JsonNode stored(UUID recipient) {
        return jdbc.queryForObject("SELECT * FROM notifications WHERE recipient_id = ?", (row, index) ->
                JSON.createObjectNode().put("id", row.getString("id")).put("eventId", row.getString("event_id"))
                        .put("workspaceId", row.getString("workspace_id")).put("type", row.getString("type"))
                        .put("title", row.getString("title")).put("content", row.getString("content"))
                        .put("referenceId", row.getString("reference_id")).put("isRead", false)
                        .put("createdAt", row.getTimestamp("created_at").toInstant().toString()).putNull("readAt")
                        .putNull("details"),
                recipient);
    }

    private int items() {
        return jdbc.queryForObject("SELECT count(*) FROM notifications WHERE workspace_id = ?", Integer.class, workspace);
    }

    private void await(int count) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (frames.size() < count && System.nanoTime() < until) Thread.sleep(10);
        settle();
        assertThat(frames).hasSize(count);
    }

    /** Leaves time for a frame that should not come. */
    private static void settle() throws InterruptedException {
        Thread.sleep(200);
    }
}
