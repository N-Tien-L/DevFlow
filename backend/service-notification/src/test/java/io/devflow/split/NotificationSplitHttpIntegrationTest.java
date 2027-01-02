package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.devflow.split.contract.auth.AuthDecisionRequest;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.AuthDecisionStatus;
import io.devflow.split.contract.auth.InternalAuthDecisionService;
import io.devflow.split.contract.auth.InternalCallerOperation;
import io.devflow.split.contract.transport.BrokerPublishStatus;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.notification.AssigneeOnlyReads;
import io.devflow.split.notification.NotificationScopedReadGateway;
import io.devflow.split.notification.NotificationSplitConsumer;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.RabbitMqSplitBroker;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.support.OpenEntityManagerInViewInterceptor;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

class NotificationSplitHttpIntegrationTest {
    private static final String API = "/api/v1/notifications";
    private static final String TOKEN = "ExponentPushToken[fixturetoken0001]";
    private static final String USER_JWT = "fixture.user.jwt";
    private static final String OTHER_JWT = "fixture.other.jwt";
    private static final String OUTSIDER_JWT = "fixture.outsider.jwt";
    private static volatile UUID user;
    private static volatile UUID other;
    private static volatile UUID outsider;
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID BOARD = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();
    private static final Instant START = Instant.parse("2026-12-20T10:00:00Z");
    private static final AtomicReference<Instant> NOW = new AtomicReference<>(START);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final byte[] KEY = HexFormat.of().formatHex(UUID.randomUUID().toString()
            .getBytes(StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
    private static final AtomicReference<AuthDecisionStatus> SESSIONS = new AtomicReference<>();
    private static final AtomicReference<AuthDecisionStatus> OWNER_SESSIONS = new AtomicReference<>();
    private static final AtomicReference<AuthDecisionStatus> WRITE_ACCESS = new AtomicReference<>();
    private static final AtomicBoolean USER_MEMBER = new AtomicBoolean();
    private static final AtomicBoolean BOARD_AVAILABLE = new AtomicBoolean();
    private static final AtomicBoolean AUTH_READS_AVAILABLE = new AtomicBoolean();
    private static final AtomicReference<String> BOARD_BATCH = new AtomicReference<>();
    private static final AtomicReference<java.time.Duration> DECISION_TTL = new AtomicReference<>();
    private static final UUID OTHER_BOARD = UUID.randomUUID();
    private static final UUID OTHER_BOARD_TASK = UUID.randomUUID();

    @TempDir static Path temp;
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("devflow_notification");
    private static ServletWebServerApplicationContext auth;
    private static ServletWebServerApplicationContext owner;
    private static ServletWebServerApplicationContext gateway;
    private static HttpServer authReads;
    private static HttpServer boardReads;
    private static HttpServer expo;
    private static final List<JsonNode> PUSHED = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static final List<Long> COMMITTED = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static final AtomicReference<String> UNREGISTERED = new AtomicReference<>();
    private static final AtomicReference<Integer> EXPO_STATUS = new AtomicReference<>();
    private static DriverManagerDataSource data;
    private static com.zaxxer.hikari.HikariDataSource pool;
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void startSplitHttp() throws Exception {
        POSTGRES.start();
        data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        Database.configureFlyway(data, "classpath:db/migration").migrate();
        Path keyFile = Files.write(temp.resolve("internal.key"), KEY);
        authReads = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        ScopedReads.registerHandler(authReads, "auth", KEY, parts -> {
            if (!AUTH_READS_AVAILABLE.get()) throw new IllegalStateException("Auth is down");
            boolean member = parts[5].equals(WORKSPACE.toString()) && (parts[6].equals(other.toString())
                    || (parts[6].equals(user.toString()) && USER_MEMBER.get()));
            // The digest asks about a list of one: its own reader.
            return parts[4].equals("members") ? parts[6] + ":" + member : Boolean.toString(member);
        });
        authReads.start();
        boardReads = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        ScopedReads.registerHandler(boardReads, "board", KEY, parts -> {
            if (!BOARD_AVAILABLE.get()) throw new IllegalStateException("Board is down");
            return switch (parts[4]) {
            case "board" -> parts[5].equals(WORKSPACE.toString()) && parts[6].equals(BOARD.toString())
                    ? "true" : "false";
            case "task-context" -> parts[5].equals(WORKSPACE.toString()) && parts[6].equals(TASK.toString())
                    ? BOARD.toString() : "";
            case "task-contexts" -> BOARD_BATCH.get() != null ? BOARD_BATCH.get()
                    : java.util.Arrays.stream(parts[6].split(",")).map(id -> id + ":" + (id.equals(TASK.toString()) ? BOARD
                            : id.equals(OTHER_BOARD_TASK.toString()) ? OTHER_BOARD : "-"))
                    .collect(java.util.stream.Collectors.joining("\n"));
            case "active-task-contexts" -> java.util.Arrays.stream(parts[6].split(","))
                    .map(id -> id + ":" + (id.equals(TASK.toString()) ? BOARD : "-"))
                    .collect(java.util.stream.Collectors.joining("\n"));
            default -> throw new IllegalArgumentException();
            };
        });
        boardReads.start();

        expo = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        expo.createContext("/push", exchange -> {
            try (exchange) {
                var messages = JSON.readTree(exchange.getRequestBody());
                messages.forEach(PUSHED::add);
                // Read on another connection, so only a committed item is visible.
                messages.forEach(message -> COMMITTED.add(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE id = ?",
                        Long.class, UUID.fromString(message.path("data").path("notificationId").asText()))));
                var tickets = new java.util.ArrayList<String>();
                messages.forEach(message -> tickets.add(message.path("to").asText().equals(UNREGISTERED.get())
                        ? "{\"status\":\"error\",\"details\":{\"error\":\"DeviceNotRegistered\"}}" : "{\"status\":\"ok\"}"));
                byte[] body = ("{\"data\":" + tickets + "}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(EXPO_STATUS.get(), body.length);
                exchange.getResponseBody().write(body);
            }
        });
        expo.start();

        // The same pool limits as the running service.
        var config = new com.zaxxer.hikari.HikariConfig();
        config.setDataSource(data);
        config.setMaximumPoolSize(3);
        config.setConnectionTimeout(4000);
        pool = new com.zaxxer.hikari.HikariDataSource(config);
        auth = start("auth", Map.of("liveAuthDecisions", new TestAuth(), "membershipReads", new TestMemberships()),
                "--devflow.split.internal-secret-file=" + keyFile);
        owner = start("notification", Map.of("notificationClock", testClock()),
                "--devflow.split.internal-secret-file=" + keyFile,
                "--devflow.split.auth-url=" + base(auth),
                "--devflow.split.auth-reads-url=http://127.0.0.1:" + authReads.getAddress().getPort(),
                "--devflow.split.board-reads-url=http://127.0.0.1:" + boardReads.getAddress().getPort(),
                "--devflow.notification.push.max-devices-per-user=3",
                "--devflow.notification.email.orphan-cleanup-cron=0 0 0 29 2 *",
                "--devflow.notification.push.enabled=true", "--devflow.notification.push.initial-backoff=1ms",
                "--devflow.notification.push.api-url=http://127.0.0.1:" + expo.getAddress().getPort() + "/push");
        gateway = start("", Map.of(), "--devflow.split.internal-secret-file=" + keyFile,
                "--devflow.split.auth-url=" + base(auth), "--devflow.split.notification-url=" + base(owner));
    }

    @AfterAll
    static void stopSplitHttp() {
        if (gateway != null) gateway.close();
        if (owner != null) owner.close();
        if (auth != null) auth.close();
        if (boardReads != null) boardReads.stop(0);
        if (authReads != null) authReads.stop(0);
        if (expo != null) expo.stop(0);
        if (pool != null) pool.close();
        HTTP.close();
        POSTGRES.close();
    }

    @BeforeEach
    void reset() {
        NOW.set(START);
        user = UUID.randomUUID();
        other = UUID.randomUUID();
        outsider = UUID.randomUUID();
        USER_MEMBER.set(true);
        AUTH_READS_AVAILABLE.set(true);
        BOARD_AVAILABLE.set(true);
        BOARD_BATCH.set(null);
        DECISION_TTL.set(java.time.Duration.ofSeconds(1));
        SESSIONS.set(AuthDecisionStatus.ALLOW);
        OWNER_SESSIONS.set(null);
        WRITE_ACCESS.set(AuthDecisionStatus.ALLOW);
        PUSHED.clear();
        COMMITTED.clear();
        UNREGISTERED.set("");
        EXPO_STATUS.set(200);
        jdbc.execute("""
                TRUNCATE notification_device_tokens, notifications, notification_receipts,
                         notification_mutes, notification_channels, notification_email_outbox,
                         notification_digest_runs, notification_preferences, split_transport_receipts, split_transport_cursors
                """);
    }

    @Test
    void deviceLifecycleValidatesAndMasksTokensEvictsTransfersAndRejectsForeignDeletion() throws Exception {
        assertThat(call("POST", API + "/devices", USER_JWT, device("bad-token", "IOS", "iPhone"), 400)
                .path("errors").path("token").isTextual()).isTrue();
        call("POST", API + "/devices", USER_JWT, device(TOKEN, "WEB", "iPhone"), 400);
        call("POST", API + "/devices", USER_JWT, device(TOKEN, "IOS", "iPhone")
                .replace("}", ",\"userId\":\"" + other + "\"}"), 400);
        var registered = request(gateway, "POST", API + "/devices", USER_JWT,
                device(TOKEN, "IOS", "  iPhone <b>16</b>  "), null, 200);
        assertThat(registered.headers().firstValue("Cache-Control")).contains("no-store");
        JsonNode first = JSON.readTree(registered.body());
        assertThat(first.path("tokenPreview").asText()).isEqualTo("ExponentPushToken[...0001]");
        assertThat(registered.body().contains(TOKEN)).isFalse();
        assertThat(first.path("deviceName").asText()).isEqualTo("iPhone b 16 /b");
        assertThat(first.path("platform").asText()).isEqualTo("IOS");

        NOW.set(START.plusSeconds(60));
        JsonNode upserted = call("POST", API + "/devices", USER_JWT, device(TOKEN, "IOS", "iPhone Pro"), 200);
        assertThat(upserted.path("id")).isEqualTo(first.path("id"));
        assertThat(upserted.path("deviceName").asText()).isEqualTo("iPhone Pro");
        assertThat(upserted.path("lastSeenAt").asText()).isEqualTo(NOW.get().toString());

        for (int i = 2; i <= 4; i++) {
            NOW.set(START.plusSeconds(i * 60L));
            call("POST", API + "/devices", USER_JWT, device(deviceToken(i), "ANDROID", "Tablet"), 200);
        }
        JsonNode devices = call("GET", API + "/devices", USER_JWT, null, 200);
        assertThat(devices.size()).isEqualTo(3);
        assertThat(devices.get(0).path("tokenPreview").asText()).isEqualTo("ExponentPushToken[...0004]");
        assertThat(devices.get(2).path("tokenPreview").asText()).isEqualTo("ExponentPushToken[...0002]");

        NOW.set(START.plusSeconds(300));
        String transfer = call("POST", API + "/devices", OTHER_JWT,
                device(deviceToken(4), "ANDROID", "Shared Tablet"), 200).path("id").asText();
        assertThat(call("GET", API + "/devices", USER_JWT, null, 200).size()).isEqualTo(2);
        assertThat(call("GET", API + "/devices", OTHER_JWT, null, 200).size()).isEqualTo(1);
        assertThat(call("DELETE", API + "/devices/" + transfer, USER_JWT, null, 404).path("code"))
                .isEqualTo(call("DELETE", API + "/devices/" + UUID.randomUUID(), USER_JWT, null, 404).path("code"));
        call("DELETE", API + "/devices/" + transfer, OTHER_JWT, null, 204);
        assertThat(call("DELETE", API + "/devices/" + transfer, OTHER_JWT, null, 404)
                .path("code").asText()).isEqualTo("DEVICE_NOT_FOUND");
        assertThat(count("SELECT count(*) FROM notification_device_tokens WHERE revoked_at IS NOT NULL")).isEqualTo(3);
        jdbc.update("UPDATE notification_device_tokens SET revoked_at = ? WHERE id = ?",
                OffsetDateTime.ofInstant(START.minusSeconds(31 * 86400L), ZoneOffset.UTC),
                UUID.fromString(first.path("id").asText()));
        owner.getBean(io.devflow.notification.internal.NotificationDeviceCleanup.class).purgeRevoked();
        assertThat(count("SELECT count(*) FROM notification_device_tokens WHERE revoked_at IS NOT NULL")).isEqualTo(2);
    }

    @Test
    void preferencesKeepLegacyFieldsAndValidateQuietHoursAndSnooze() throws Exception {
        JsonNode defaults = call("GET", API + "/preferences", USER_JWT, null, 200);
        assertThat(defaults.path("pushEnabled").asBoolean()).isTrue();
        assertThat(defaults.path("quietHoursEnabled").asBoolean()).isFalse();
        assertThat(defaults.path("quietHoursStart").asText()).isEqualTo("22:00");
        assertThat(defaults.path("quietHoursEnd").asText()).isEqualTo("07:00");
        assertThat(defaults.path("criticalBypassEnabled").asBoolean()).isTrue();
        assertThat(defaults.path("snoozeUntil").isNull()).isTrue();
        assertThat(defaults.path("emailLanguage").asText()).isEqualTo("vi");
        call("PUT", API + "/preferences", USER_JWT, prefs(0, "UTC", ",\"emailLanguage\":\"fr\""), 400);

        assertThat(call("PUT", API + "/preferences", USER_JWT, prefs(0, "UTC",
                ",\"quietHoursEnabled\":true,\"quietHoursStart\":\"08:00\",\"quietHoursEnd\":\"08:00\""), 400)
                .path("code").asText()).isEqualTo("INVALID_NOTIFICATION_REQUEST");
        call("PUT", API + "/preferences", USER_JWT, prefs(0, "UTC",
                ",\"snoozeUntil\":\"" + START.plusSeconds(31 * 86400L) + "\""), 400);
        assertThat(count("SELECT count(*) FROM notification_preferences")).isZero();

        Instant snooze = START.plusSeconds(7200);
        String settings = ",\"pushEnabled\":false,\"quietHoursEnabled\":true,\"quietHoursStart\":\"23:00\","
                + "\"quietHoursEnd\":\"06:30\",\"criticalBypassEnabled\":false,\"snoozeUntil\":\"" + snooze + "\",\"emailLanguage\":\"en\"";
        JsonNode updated = call("PUT", API + "/preferences", USER_JWT, prefs(0, "UTC", settings), 200);
        assertThat(updated.path("version").asInt()).isEqualTo(1);
        assertThat(updated.path("pushEnabled").asBoolean()).isFalse();
        assertThat(updated.path("quietHoursEnabled").asBoolean()).isTrue();
        assertThat(updated.path("quietHoursStart").asText()).isEqualTo("23:00");
        assertThat(updated.path("quietHoursEnd").asText()).isEqualTo("06:30");
        assertThat(updated.path("criticalBypassEnabled").asBoolean()).isFalse();
        assertThat(updated.path("emailLanguage").asText()).isEqualTo("en");
        assertThat(updated.path("snoozeUntil").asText()).isEqualTo(snooze.toString());

        JsonNode legacy = call("PUT", API + "/preferences", USER_JWT, prefs(1, "Asia/Ho_Chi_Minh", ""), 200);
        assertThat(legacy.path("zoneId").asText()).isEqualTo("Asia/Ho_Chi_Minh");
        assertThat(legacy.path("version").asInt()).isEqualTo(2);
        for (String field : List.of("pushEnabled", "quietHoursEnabled", "quietHoursStart", "quietHoursEnd",
                "criticalBypassEnabled", "snoozeUntil", "emailLanguage")) {
            assertThat(legacy.path(field)).isEqualTo(updated.path(field));
        }

        JsonNode cleared = call("PUT", API + "/preferences", USER_JWT,
                prefs(2, "UTC", ",\"clearSnooze\":true"), 200);
        assertThat(cleared.path("version").asInt()).isEqualTo(3);
        assertThat(cleared.path("snoozeUntil").isNull()).isTrue();
        assertThat(cleared.path("pushEnabled").asBoolean()).isFalse();
        assertThat(cleared.path("quietHoursEnabled").asBoolean()).isTrue();
    }

    @Test
    void inboxActionsHideForeignRowsAndHardDeletePreservesReceiptsThroughReplay() throws Exception {
        try (var rabbit = new RabbitMQContainer("rabbitmq:3.13-management-alpine")) {
            rabbit.start();
            try (var broker = new RabbitMqSplitBroker(rabbit.getHost(), rabbit.getAmqpPort(),
                    rabbit.getAdminUsername(), rabbit.getAdminPassword(), 5000)) {
                broker.declareAndBindDestinationQueue("notification");
                var consumer = new NotificationSplitConsumer(data, new JdbcSplitTransportStore(data, null),
                        new AssigneeOnlyReads() {
                            @Override
                            public java.util.Optional<UUID> activeBoardId(UUID workspaceId, UUID taskId) {
                                return java.util.Optional.of(new UUID(0, 1));
                            }

                            public boolean isWorkspaceMember(UUID workspace, UUID actor) { return user.equals(actor); }
                            public List<UUID> currentOrderedAssigneeIds(UUID workspace, UUID task) { return List.of(user); }
                        });
                var event = new SplitEventEnvelope(UUID.randomUUID(), "task.assigned", 1, START, UUID.randomUUID(),
                        TASK, WORKSPACE, TASK, "board", "notification", 1L,
                        "{\"taskId\":\"" + TASK + "\",\"assigneeId\":\"" + user + "\"}");
                assertThat(deliver(broker, consumer, event)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
                JsonNode page = call("GET", API + "?page=0&size=1", USER_JWT, null, 200);
                assertThat(page.path("content").size()).isEqualTo(1);
                String id = page.path("content").get(0).path("id").asText();
                assertThat(call("GET", API, OTHER_JWT, null, 200).path("content").size()).isZero();
                assertThat(call("GET", API + "/unread-count", USER_JWT, null, 200).path("count").asLong()).isOne();
                assertThat(call("DELETE", API + "/" + id, OTHER_JWT, null, 404).path("code").asText())
                        .isEqualTo("NOTIFICATION_NOT_FOUND");
                assertThat(call("PATCH", API + "/" + id + "/read", OTHER_JWT, null, 404).path("code"))
                        .isEqualTo(call("PATCH", API + "/" + UUID.randomUUID() + "/read", OTHER_JWT, null, 404)
                                .path("code"));
                assertThat(call("PATCH", API + "/" + id + "/read", USER_JWT, null, 200).path("isRead").asBoolean())
                        .isTrue();
                jdbc.update("UPDATE notifications SET read_at = NULL WHERE id = ?", UUID.fromString(id));
                assertThat(call("POST", API + "/read-all", OTHER_JWT, null, 200).path("updated").asInt()).isZero();
                assertThat(call("POST", API + "/read-all", USER_JWT, null, 200).path("updated").asInt()).isOne();
                call("DELETE", API + "/" + id, USER_JWT, null, 204);
                assertThat(call("GET", API + "/unread-count", USER_JWT, null, 200).path("count").asLong()).isZero();
                assertThat(count("SELECT count(*) FROM notification_receipts")).isOne();
                jdbc.update("DELETE FROM split_transport_receipts WHERE event_id = ?", event.eventId());
                jdbc.execute("DELETE FROM split_transport_cursors");
                assertThat(deliver(broker, consumer, event)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
                assertThat(count("SELECT count(*) FROM notifications")).isZero();
                assertThat(count("SELECT count(*) FROM notification_receipts")).isOne();
                call("DELETE", API + "/" + id, USER_JWT, null, 404);
            }
        }
    }

    @Test
    void workspaceMuteInheritsToBoardAndTaskAndCancelsPersistedOutbox() throws Exception {
        assertThat(call("POST", API + "/mute", USER_JWT, mute("WORKSPACE", BOARD), 400).path("code").asText())
                .isEqualTo("INVALID_NOTIFICATION_REQUEST");
        call("POST", API + "/mute", OUTSIDER_JWT, mute("WORKSPACE", WORKSPACE), 404);
        call("PUT", API + "/preferences", USER_JWT, prefs(0, "UTC", "").replace(
                "\"MENTION\":{\"inApp\":true,\"email\":\"OFF\"}",
                "\"MENTION\":{\"inApp\":true,\"email\":\"DAILY\"}"), 200);
        assertThat(count("SELECT count(*) FROM notification_preferences WHERE next_due_at IS NOT NULL")).isOne();

        insertOutbox();
        call("POST", API + "/mute", USER_JWT, mute("WORKSPACE", WORKSPACE), 204);
        assertThat(count("SELECT count(*) FROM notification_email_outbox WHERE status = 'CANCELLED'")).isOne();
        for (String query : List.of("BOARD&targetId=" + BOARD, "TASK&targetId=" + TASK)) {
            JsonNode status = call("GET", API + "/mute?workspaceId=" + WORKSPACE + "&scope=" + query,
                    USER_JWT, null, 200);
            assertThat(status.path("muted").asBoolean()).isFalse();
            assertThat(status.path("effectiveMuted").asBoolean()).isTrue();
        }
        JsonNode mutes = call("GET", API + "/mutes?workspaceId=" + WORKSPACE, USER_JWT, null, 200);
        assertThat(mutes.size()).isOne();
        assertThat(mutes.get(0).path("scope").asText()).isEqualTo("WORKSPACE");
        assertThat(mutes.get(0).path("targetId").asText()).isEqualTo(WORKSPACE.toString());

        insertOutbox();
        call("POST", API + "/mute", USER_JWT, mute("BOARD", BOARD), 204);
        assertThat(count("SELECT count(*) FROM notification_email_outbox WHERE status = 'CANCELLED'")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM notification_mutes")).isEqualTo(2);
        USER_MEMBER.set(false);
        call("GET", API + "/mute?workspaceId=" + WORKSPACE + "&scope=WORKSPACE&targetId=" + WORKSPACE,
                USER_JWT, null, 404);
        assertThat(call("GET", API + "/mutes", USER_JWT, null, 200).size()).isZero();
        assertThat(call("GET", API + "/mutes?workspaceId=" + WORKSPACE, USER_JWT, null, 200).size()).isZero();
        assertThat(count("SELECT count(*) FROM notification_mutes")).isEqualTo(2);
    }

    @Test
    void forgedCallerMissingRevokedAndPatCredentialsAndAuthOutageFailWithoutWrites() throws Exception {
        String path = API + "/devices";
        String body = device(TOKEN, "IOS", "iPhone");
        request(gateway, "POST", path, USER_JWT, body, "forged", 403);
        request(owner, "POST", path, USER_JWT, body, "forged", 403);
        request(owner, "POST", path, USER_JWT, body, null, 403);
        request(owner, "POST", path, null, body, "signed", 401);
        call("POST", path, null, body, 401);
        call("POST", path, "dfp_fixture", body, 401);
        request(owner, "POST", path, "dfp_fixture", body, "signed", 401);
        SESSIONS.set(AuthDecisionStatus.DENY_REVOKED);
        call("POST", path, USER_JWT, body, 401);
        request(owner, "POST", path, USER_JWT, body, "signed", 401);
        SESSIONS.set(AuthDecisionStatus.UNAVAILABLE_DEPENDENCY);
        call("POST", path, USER_JWT, body, 503);
        request(owner, "POST", path, USER_JWT, body, "signed", 503);

        SESSIONS.set(AuthDecisionStatus.ALLOW);
        OWNER_SESSIONS.set(AuthDecisionStatus.DENY_REVOKED);
        call("POST", path, USER_JWT, body, 401);
        OWNER_SESSIONS.set(AuthDecisionStatus.UNAVAILABLE_DEPENDENCY);
        call("POST", path, USER_JWT, body, 503);
        OWNER_SESSIONS.set(null);
        assertThat(count("SELECT count(*) FROM notification_device_tokens")).isZero();

        WRITE_ACCESS.set(null);
        call("POST", API + "/mute", USER_JWT, mute("WORKSPACE", WORKSPACE), 503);
        WRITE_ACCESS.set(AuthDecisionStatus.UNAVAILABLE_DEPENDENCY);
        call("POST", API + "/mute", USER_JWT, mute("WORKSPACE", WORKSPACE), 503);
        WRITE_ACCESS.set(AuthDecisionStatus.DENY_FORBIDDEN);
        call("POST", API + "/mute", USER_JWT, mute("WORKSPACE", WORKSPACE), 404);
        assertThat(count("SELECT count(*) FROM notification_mutes")).isZero();
        assertThat(count("SELECT count(*) FROM notification_preferences")).isZero();
    }

    @Test
    void boardMuteKeepsMailForOtherBoardsAndUnmuteRestoresTheBoard() throws Exception {
        insertOutbox();
        insertOutbox(OTHER_BOARD, OTHER_BOARD_TASK);
        call("POST", API + "/mute", USER_JWT, mute("BOARD", BOARD), 204);
        assertThat(count("SELECT count(*) FROM notification_email_outbox WHERE status = 'CANCELLED' AND task_id = '"
                + TASK + "'")).isOne();
        assertThat(count("SELECT count(*) FROM notification_email_outbox WHERE status <> 'CANCELLED' AND task_id = '"
                + OTHER_BOARD_TASK + "'")).isOne();
        call("POST", API + "/mute", USER_JWT, mute("BOARD", BOARD).replace("\"muted\":true", "\"muted\":false"), 204);
        assertThat(count("SELECT count(*) FROM notification_mutes")).isZero();
    }

    @Test
    void boardOutageRejectsMuteWithoutWrites() throws Exception {
        insertOutbox();
        BOARD_AVAILABLE.set(false);
        call("POST", API + "/mute", USER_JWT, mute("BOARD", BOARD), 503);
        call("POST", API + "/mute", USER_JWT, mute("TASK", TASK), 503);
        call("GET", API + "/mute?workspaceId=" + WORKSPACE + "&scope=BOARD&targetId=" + BOARD, USER_JWT, null, 503);
        assertThat(count("SELECT count(*) FROM notification_mutes")).isZero();
        assertThat(count("SELECT count(*) FROM notification_email_outbox WHERE status = 'CANCELLED'")).isZero();
    }

    @Test
    void inboxHidesWorkspacesTheUserCanNoLongerAccess() throws Exception {
        UUID hidden = insertInboxItem(WORKSPACE);
        UUID system = insertInboxItem(null);
        assertThat(call("GET", API, USER_JWT, null, 200).path("content").size()).isEqualTo(2);

        USER_MEMBER.set(false);
        JsonNode page = call("GET", API, USER_JWT, null, 200).path("content");
        assertThat(page.size()).isOne();
        assertThat(page.get(0).path("id").asText()).isEqualTo(system.toString());
        assertThat(call("GET", API + "/unread-count", USER_JWT, null, 200).path("count").asLong()).isOne();
        call("PATCH", API + "/" + hidden + "/read", USER_JWT, null, 404);
        call("DELETE", API + "/" + hidden, USER_JWT, null, 404);
        assertThat(call("POST", API + "/read-all", USER_JWT, null, 200).path("updated").asInt()).isOne();
        assertThat(count("SELECT count(*) FROM notifications WHERE id = '" + hidden + "' AND read_at IS NULL")).isOne();
    }

    @Test
    void aCollectedAlertIsHiddenWithAnyOfTheWorkspacesThatItNames() throws Exception {
        UUID digest = insertInboxItem(null);
        jdbc.update("UPDATE notifications SET type = 'risk.deadline_digest', details = ?::jsonb WHERE id = ?",
                "{\"tasks\":[{\"id\":\"" + TASK + "\",\"workspaceId\":\"" + WORKSPACE
                        + "\",\"key\":\"T-001\",\"title\":\"Private\"}],\"total\":1}", digest);
        JsonNode page = call("GET", API, USER_JWT, null, 200).path("content");
        assertThat(page.get(0).path("details").path("tasks").get(0).path("key").asText()).isEqualTo("T-001");

        USER_MEMBER.set(false);
        assertThat(call("GET", API, USER_JWT, null, 200).path("content").size()).isZero();
        assertThat(call("GET", API + "/unread-count", USER_JWT, null, 200).path("count").asLong()).isZero();
        call("PATCH", API + "/" + digest + "/read", USER_JWT, null, 404);
        call("DELETE", API + "/" + digest, USER_JWT, null, 404);
    }

    @Test
    void everyInboxResponseForbidsCaching() throws Exception {
        for (String path : List.of("", "/unread-count", "/preferences", "/devices")) {
            for (var server : List.of(owner, gateway)) {
                var response = request(server, "GET", API + path, USER_JWT, null, server == owner ? "signed" : null, 200);
                assertThat(response.headers().allValues("Cache-Control")).as(path).containsExactly("no-store");
            }
        }
    }

    @Test
    void writeThatOutlivesTheAuthDecisionIsRolledBack() throws Exception {
        String id = call("POST", API + "/devices", USER_JWT, device(TOKEN, "IOS", "iPhone"), 200).path("id").asText();
        UUID item = insertInboxItem(null);
        DECISION_TTL.set(java.time.Duration.ofMillis(500));
        try (var lock = data.getConnection()) {
            lock.setAutoCommit(false);
            try (var statement = lock.createStatement()) {
                statement.execute("SELECT 1 FROM notification_device_tokens FOR UPDATE");
                statement.execute("SELECT 1 FROM notifications FOR UPDATE");
            }
            var revoke = java.util.concurrent.CompletableFuture.supplyAsync(() -> owned("DELETE", "/devices/" + id));
            var read = java.util.concurrent.CompletableFuture.supplyAsync(() -> owned("PATCH", "/" + item + "/read"));
            Thread.sleep(900);
            lock.rollback();
            assertThat(revoke.join()).isEqualTo(503);
            assertThat(read.join()).isEqualTo(503);
        }
        assertThat(count("SELECT count(*) FROM notification_device_tokens WHERE revoked_at IS NULL")).isOne();
        assertThat(count("SELECT count(*) FROM notifications WHERE read_at IS NULL")).isOne();
    }

    @Test
    void incompleteOrUnexpectedBoardRepliesCancelNothing() throws Exception {
        insertOutbox();
        insertOutbox(OTHER_BOARD, OTHER_BOARD_TASK);
        String target = TASK + ":" + BOARD;
        String unrelated = OTHER_BOARD_TASK + ":" + OTHER_BOARD;
        for (String reply : List.of("", target, target + "\n" + target, target + "\n" + unrelated + "\n" + unrelated,
                target + "\n" + UUID.randomUUID() + ":" + BOARD, target + "\n" + OTHER_BOARD_TASK + ":",
                target + "\n" + OTHER_BOARD_TASK)) {
            BOARD_BATCH.set(reply);
            assertThat(status(gateway, "POST", API + "/mute", USER_JWT, mute("BOARD", BOARD), false)).as(reply).isEqualTo(503);
        }
        assertThat(count("SELECT count(*) FROM notification_mutes")).isZero();
        assertThat(count("SELECT count(*) FROM notification_email_outbox WHERE status = 'CANCELLED'")).isZero();
        // An explicitly missing task keeps the monolith's meaning: its mail is cancelled.
        BOARD_BATCH.set(target + "\n" + OTHER_BOARD_TASK + ":-");
        call("POST", API + "/mute", USER_JWT, mute("BOARD", BOARD), 204);
        assertThat(count("SELECT count(*) FROM notification_email_outbox WHERE status = 'CANCELLED'")).isEqualTo(2);
    }

    @Test
    void readThatOutlivesTheAuthDecisionReturnsNothing() throws Exception {
        insertInboxItem(null);
        DECISION_TTL.set(java.time.Duration.ofMillis(400));
        var held = List.of(pool.getConnection(), pool.getConnection(), pool.getConnection());
        try {
            var requests = java.util.stream.Stream.of("", "/unread-count", "/devices", "/preferences")
                    .map(path -> java.util.concurrent.CompletableFuture.supplyAsync(() -> owned("GET", path))).toList();
            Thread.sleep(800);
            for (var connection : held) connection.close();
            for (var request : requests) assertThat(request.join()).isEqualTo(503);
        } finally {
            for (var connection : held) connection.close();
        }
    }

    @Test
    void evictionThatOutlivesTheAuthDecisionRollsBackTheRegistration() throws Exception {
        for (int i = 1; i <= 3; i++) {
            NOW.set(START.plusSeconds(i));
            call("POST", API + "/devices", USER_JWT, device(deviceToken(i), "IOS", "iPhone"), 200);
        }
        NOW.set(START.plusSeconds(4));
        DECISION_TTL.set(java.time.Duration.ofMillis(500));
        try (var lock = data.getConnection()) {
            lock.setAutoCommit(false);
            try (var statement = lock.createStatement()) {
                statement.execute("SELECT 1 FROM notification_device_tokens WHERE token = '" + deviceToken(1) + "' FOR UPDATE");
            }
            var registration = java.util.concurrent.CompletableFuture.supplyAsync(() -> status(owner, "POST",
                    API + "/devices", USER_JWT, device(deviceToken(4), "IOS", "iPhone"), true));
            Thread.sleep(900);
            lock.rollback();
            assertThat(registration.join()).isEqualTo(503);
        }
        assertThat(count("SELECT count(*) FROM notification_device_tokens WHERE token = '" + deviceToken(4) + "'")).isZero();
        assertThat(count("SELECT count(*) FROM notification_device_tokens WHERE revoked_at IS NULL")).isEqualTo(3);
    }

    @Test
    void ownerNeverWorksPastTheDeadlineSetByTheGateway() throws Exception {
        Instant past = Instant.now().minusMillis(1);
        assertThat(signed("GET", "", past)).isEqualTo(503);
        assertThat(signed("GET", "", null)).isEqualTo(403);
        UUID item = insertInboxItem(null);
        DECISION_TTL.set(java.time.Duration.ofSeconds(2));
        try (var lock = data.getConnection()) {
            lock.setAutoCommit(false);
            try (var statement = lock.createStatement()) {
                statement.execute("SELECT 1 FROM notifications FOR UPDATE");
            }
            var read = java.util.concurrent.CompletableFuture.supplyAsync(
                    () -> signed("PATCH", "/" + item + "/read", Instant.now().plusMillis(500)));
            Thread.sleep(900);
            lock.rollback();
            assertThat(read.join()).isEqualTo(503);
        }
        assertThat(count("SELECT count(*) FROM notifications WHERE read_at IS NULL")).isOne();
    }

    @Test
    void concurrentRegistrationsNeverExceedTheDeviceCap() throws Exception {
        for (int round = 0; round < 10; round++) {
            user = UUID.randomUUID(); // a fresh rate limit quota
            jdbc.execute("TRUNCATE notification_device_tokens");
            call("POST", API + "/devices", USER_JWT, device(deviceToken(1), "IOS", "iPhone"), 200);
            call("POST", API + "/devices", USER_JWT, device(deviceToken(2), "IOS", "iPhone"), 200);
            assertThat(overlapping(USER_JWT, deviceToken(3), USER_JWT, deviceToken(4))).containsOnly(200);
            assertThat(count("SELECT count(*) FROM notification_device_tokens WHERE revoked_at IS NULL")).isEqualTo(3);
        }
    }

    /** Holds both inserts back on a table lock, so that the two transactions really overlap. */
    private static List<Integer> overlapping(String jwt, String token, String otherJwt, String otherToken) throws Exception {
        try (var lock = data.getConnection()) {
            lock.setAutoCommit(false);
            try (var statement = lock.createStatement()) {
                statement.execute("LOCK TABLE notification_device_tokens IN SHARE MODE");
            }
            var one = java.util.concurrent.CompletableFuture.supplyAsync(() -> registered(jwt, device(token, "IOS", "iPhone")));
            var two = java.util.concurrent.CompletableFuture.supplyAsync(
                    () -> registered(otherJwt, device(otherToken, "IOS", "iPhone")));
            Thread.sleep(250);
            lock.rollback();
            return List.of(one.join(), two.join());
        }
    }

    @Test
    void concurrentRegistrationsLeaveOneActiveOwnerPerToken() throws Exception {
        for (int round = 0; round < 15; round++) {
            String token = "ExponentPushToken[racetoken" + (1000 + round) + "]";
            assertThat(overlapping(USER_JWT, token, OTHER_JWT, token)).containsOnly(200);
            assertThat(count("SELECT count(*) FROM notification_device_tokens WHERE revoked_at IS NULL AND token = '"
                    + token + "'")).isOne();
        }
    }

    @Test
    void newAlertsPushOnceAfterCommitAndSummariesNeverPush() throws Exception {
        call("POST", API + "/devices", USER_JWT, device(TOKEN, "IOS", "iPhone"), 200);
        UUID pipeline = UUID.randomUUID();
        var failure = ciFailure(pipeline);
        var summary = ciSummary(pipeline);

        assertThat(alert(failure)).containsExactly(TOKEN);
        assertThat(PUSHED.getFirst().path("data").path("referenceId").asText()).isEqualTo(TASK.toString());
        assertThat(COMMITTED).containsExactly(1L);
        assertThat(alert(failure)).isEmpty();
        assertThat(alert(summary)).isEmpty();
        assertThat(inbox()).containsExactly("The parser rejected a date.");

        // The summary can win the race. The late failure still pushes once, without the AI text.
        UUID second = UUID.randomUUID();
        assertThat(alert(ciSummary(second))).isEmpty();
        assertThat(alert(ciFailure(second))).containsExactly(TOKEN);
        assertThat(PUSHED.getFirst().path("body").asText()).startsWith("A CI run failed");
        assertThat(inbox()).containsExactly("The parser rejected a date.", "The parser rejected a date.");
    }

    @Test
    void mutesAndClosedChannelsWithholdAlertsAndKeepTheReceipt() throws Exception {
        call("POST", API + "/devices", USER_JWT, device(TOKEN, "IOS", "iPhone"), 200);
        for (var target : Map.of("WORKSPACE", WORKSPACE, "BOARD", BOARD, "TASK", TASK).entrySet()) {
            call("POST", API + "/mute", USER_JWT, mute(target.getKey(), target.getValue()), 204);
            var assigned = boardEvent("task.assigned");
            assertThat(alert(assigned)).as(target.getKey()).isEmpty();
            assertThat(inbox()).as(target.getKey()).isEmpty();
            assertThat(count("SELECT count(*) FROM notification_receipts WHERE event_id = '"
                    + assigned.eventId() + "'")).isOne();
            // Updates without a channel setting stay in the inbox and only lose their push.
            assertThat(alert(boardEvent("task.status_changed"))).as(target.getKey()).isEmpty();
            assertThat(inbox()).as(target.getKey()).hasSize(1);
            jdbc.execute("TRUNCATE notification_mutes, notifications");
        }
        call("PUT", API + "/preferences", USER_JWT, prefs(0, "UTC", "").replace(
                "\"CI_FAILURE\":{\"inApp\":true", "\"CI_FAILURE\":{\"inApp\":false"), 200);
        assertThat(alert(ciFailure(UUID.randomUUID()))).isEmpty();
        assertThat(inbox()).isEmpty();
        assertThat(alert(boardEvent("task.assigned"))).containsExactly(TOKEN);
    }

    @Test
    void quietHoursAndSnoozeHoldPushesUnlessACriticalAlertMayBypass() throws Exception {
        call("POST", API + "/devices", USER_JWT, device(TOKEN, "IOS", "iPhone"), 200);
        String overnight = ",\"quietHoursEnabled\":true,\"quietHoursStart\":\"22:00\",\"quietHoursEnd\":\"07:00\"";
        call("PUT", API + "/preferences", USER_JWT, prefs(0, "UTC", overnight), 200);
        assertThat(alert(boardEvent("task.assigned"))).containsExactly(TOKEN);
        for (String time : List.of("2026-12-20T22:00:00Z", "2026-12-21T06:59:00Z")) {
            NOW.set(Instant.parse(time));
            assertThat(alert(boardEvent("task.assigned"))).as(time).isEmpty();
            assertThat(alert(ciFailure(UUID.randomUUID()))).as(time).containsExactly(TOKEN);
        }
        NOW.set(Instant.parse("2026-12-21T07:00:00Z"));
        assertThat(alert(boardEvent("task.assigned"))).containsExactly(TOKEN);

        call("PUT", API + "/preferences", USER_JWT, prefs(1, "UTC",
                ",\"quietHoursEnabled\":false,\"snoozeUntil\":\"2026-12-21T09:00:00Z\""), 200);
        assertThat(alert(boardEvent("task.assigned"))).isEmpty();
        assertThat(alert(ciFailure(UUID.randomUUID()))).containsExactly(TOKEN);
        call("PUT", API + "/preferences", USER_JWT, prefs(2, "UTC", ",\"criticalBypassEnabled\":false"), 200);
        assertThat(alert(ciFailure(UUID.randomUUID()))).isEmpty();
        NOW.set(Instant.parse("2026-12-21T09:00:00Z"));
        assertThat(alert(ciFailure(UUID.randomUUID()))).containsExactly(TOKEN);

        call("PUT", API + "/preferences", USER_JWT, prefs(3, "UTC",
                ",\"pushEnabled\":false,\"criticalBypassEnabled\":true"), 200);
        assertThat(alert(ciFailure(UUID.randomUUID()))).isEmpty();
        assertThat(inbox()).as("push settings never hide inbox items").hasSize(11);
    }

    @Test
    void onlyAnUrgentDeadlineAlertEndsTheQuietHours() throws Exception {
        call("POST", API + "/devices", USER_JWT, device(TOKEN, "IOS", "iPhone"), 200);
        call("PUT", API + "/preferences", USER_JWT, prefs(0, "UTC",
                ",\"quietHoursEnabled\":true,\"quietHoursStart\":\"22:00\",\"quietHoursEnd\":\"07:00\""), 200);
        assertThat(deadlineAlert("MEDIUM")).containsExactly(TOKEN);
        assertThat(PUSHED.getFirst().path("title").asText()).isEqualTo("Deadline at risk");

        NOW.set(Instant.parse("2026-12-20T23:00:00Z"));
        assertThat(deadlineAlert("MEDIUM")).isEmpty();
        assertThat(deadlineAlert("LOW")).isEmpty();
        assertThat(deadlineAlert("HIGH")).containsExactly(TOKEN);
        assertThat(inbox()).hasSize(4);
    }

    @Test
    void providerFailuresAreBoundedAndOnlyUnregisteredDevicesAreRevoked() throws Exception {
        call("POST", API + "/devices", USER_JWT, device(TOKEN, "IOS", "iPhone"), 200);
        call("POST", API + "/devices", USER_JWT, device(deviceToken(2), "ANDROID", "Tablet"), 200);
        EXPO_STATUS.set(503);
        assertThat(alert(boardEvent("task.assigned"))).hasSize(6);
        assertThat(inbox()).hasSize(1);

        EXPO_STATUS.set(200);
        UNREGISTERED.set(TOKEN);
        assertThat(alert(boardEvent("task.assigned"))).containsExactlyInAnyOrder(TOKEN, deviceToken(2));
        assertThat(alert(boardEvent("task.assigned"))).containsExactly(deviceToken(2));
        assertThat(inbox()).hasSize(3);

        // A transferred phone stops receiving its previous owner's alerts.
        call("POST", API + "/devices", OTHER_JWT, device(deviceToken(2), "ANDROID", "Tablet"), 200);
        assertThat(alert(boardEvent("task.assigned"))).isEmpty();
    }

    @Test
    void aFailedRecipientLookupRetriesTheWholeFanoutWithoutDuplicates() throws Exception {
        call("POST", API + "/devices", USER_JWT, device(TOKEN, "IOS", "iPhone"), 200);
        call("POST", API + "/devices", OTHER_JWT, device(deviceToken(2), "IOS", "iPhone"), 200);
        var failure = ciFailure(UUID.randomUUID());
        var available = new AtomicBoolean();
        var consumer = pushingConsumer(actor -> {
            if (actor.equals(other) && !available.get()) throw new IllegalStateException("Auth is down");
            return true;
        }, List.of(user, other, user));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> consumer.consume(failure, NOW.get()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(pushedTokens()).isEmpty();
        assertThat(count("SELECT count(*) FROM notifications")).isZero();

        available.set(true);
        assertThat(consumer.consume(failure, NOW.get())).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(pushedTokens()).containsExactlyInAnyOrder(TOKEN, deviceToken(2));
        assertThat(count("SELECT count(*) FROM notifications")).isEqualTo(2);
    }

    @Test
    void aRemovedMemberGetsNoItemNoWaitingPushAndNoInbox() throws Exception {
        call("POST", API + "/devices", USER_JWT, device(TOKEN, "IOS", "iPhone"), 200);
        call("POST", API + "/devices", OTHER_JWT, device(deviceToken(2), "IOS", "iPhone"), 200);
        var membership = reads(actor -> !actor.equals(user) || USER_MEMBER.get(), List.of(user, other));
        var consumer = new NotificationSplitConsumer(data, new JdbcSplitTransportStore(data, null), membership,
                NotificationApplication.phone(
                        owner.getBean(io.devflow.notification.internal.NotificationDelivery.class), membership));
        var release = new java.util.concurrent.CountDownLatch(1);
        owner.getBean("notificationPushExecutor", org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor.class)
                .submit(() -> release.await(10, java.util.concurrent.TimeUnit.SECONDS));
        try {
            consumer.consume(ciFailure(UUID.randomUUID()), NOW.get());
            assertThat(inbox()).hasSize(1);
            USER_MEMBER.set(false);
        } finally {
            release.countDown();
        }
        assertThat(pushedTokens()).as("the push that waited").containsExactly(deviceToken(2));

        consumer.consume(ciFailure(UUID.randomUUID()), NOW.get());
        assertThat(pushedTokens()).containsExactly(deviceToken(2), deviceToken(2));
        assertThat(inbox()).as("items stored after the removal").hasSize(1);
        assertThat(call("GET", API, USER_JWT, null, 200).path("content")).isEmpty();
        call("POST", API + "/mute", USER_JWT, mute("BOARD", BOARD), 404);
    }

    @Test
    void aPushIsDroppedWhenMembershipCannotBeConfirmed() throws Exception {
        call("POST", API + "/devices", USER_JWT, device(TOKEN, "IOS", "iPhone"), 200);
        var asked = new java.util.concurrent.atomic.AtomicInteger();
        var membership = reads(actor -> {
            if (asked.incrementAndGet() > 1) throw new IllegalStateException("Auth is down");
            return true;
        }, List.of(user));
        new NotificationSplitConsumer(data, new JdbcSplitTransportStore(data, null), membership,
                NotificationApplication.phone(
                        owner.getBean(io.devflow.notification.internal.NotificationDelivery.class), membership))
                .consume(ciFailure(UUID.randomUUID()), NOW.get());
        assertThat(pushedTokens()).isEmpty();
        assertThat(inbox()).hasSize(1);
    }

    @Test
    void aMuteStillStopsAPushThatIsWaiting() throws Exception {
        call("POST", API + "/devices", USER_JWT, device(TOKEN, "IOS", "iPhone"), 200);
        var release = new java.util.concurrent.CountDownLatch(1);
        owner.getBean("notificationPushExecutor", org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor.class)
                .submit(() -> release.await(10, java.util.concurrent.TimeUnit.SECONDS));
        try {
            pushingConsumer(user::equals, List.of(user)).consume(ciFailure(UUID.randomUUID()), NOW.get());
            call("POST", API + "/mute", USER_JWT, mute("BOARD", BOARD), 204);
        } finally {
            release.countDown();
        }
        assertThat(pushedTokens()).isEmpty();
        assertThat(inbox()).hasSize(1);
    }

    @Test
    void pushIsRequestedOnlyAfterEveryRecipientCommitted() throws Exception {
        var visible = new java.util.ArrayList<Long>();
        var consumer = new NotificationSplitConsumer(data, new JdbcSplitTransportStore(data, null),
                reads(actor -> true, List.of(user, other)), (type, recipient, board, item) -> visible.add(
                        count("SELECT count(*) FROM notifications WHERE event_id = '" + item.eventId() + "'")));
        var failure = ciFailure(UUID.randomUUID());
        jdbc.execute("ALTER TABLE notifications ADD CONSTRAINT second_insert_fails CHECK (recipient_id <> '" + other + "')");
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> consumer.consume(failure, NOW.get()))
                    .isInstanceOf(java.sql.SQLException.class);
        } finally {
            jdbc.execute("ALTER TABLE notifications DROP CONSTRAINT second_insert_fails");
        }
        assertThat(visible).isEmpty();
        assertThat(count("SELECT count(*) FROM notifications")).isZero();
        assertThat(consumer.consume(failure, NOW.get())).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(visible).containsExactly(2L, 2L);
    }

    /** Consumes one event for the assigned user and returns the tokens Expo received for it. */
    private static List<String> alert(SplitEventEnvelope event) throws Exception {
        PUSHED.clear();
        pushingConsumer(user::equals, List.of(user, outsider)).consume(event, NOW.get());
        return pushedTokens();
    }

    private static NotificationSplitConsumer pushingConsumer(java.util.function.Predicate<UUID> member,
            List<UUID> assignees) {
        var delivery = owner.getBean(io.devflow.notification.internal.NotificationDelivery.class);
        return new NotificationSplitConsumer(data, new JdbcSplitTransportStore(data, null),
                reads(member, assignees), delivery::push);
    }

    private static NotificationScopedReadGateway reads(java.util.function.Predicate<UUID> member,
            List<UUID> assignees) {
        return new AssigneeOnlyReads() {
            public boolean isWorkspaceMember(UUID workspace, UUID actor) { return member.test(actor); }
            public List<UUID> currentOrderedAssigneeIds(UUID workspace, UUID task) { return assignees; }
            public java.util.Optional<UUID> activeBoardId(UUID workspace, UUID task) {
                return java.util.Optional.of(BOARD);
            }
        };
    }

    private static List<String> pushedTokens() throws Exception {
        // The push pool has one core thread and a queue, so this task runs after every earlier push.
        owner.getBean("notificationPushExecutor", org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor.class)
                .submit(() -> { }).get();
        return PUSHED.stream().map(message -> message.path("to").asText()).toList();
    }

    private static List<String> inbox() {
        return jdbc.queryForList("SELECT content FROM notifications WHERE recipient_id = ?", String.class, user);
    }

    private static SplitEventEnvelope boardEvent(String type) {
        return event(UUID.randomUUID(), type, "board", TASK,
                "{\"taskId\":\"" + TASK + "\",\"assigneeId\":\"" + user + "\"}");
    }

    /** Through the same push as in the running service, which gets the severity. */
    private static List<String> deadlineAlert(String severity) throws Exception {
        PUSHED.clear();
        var reads = new AssigneeOnlyReads() {
            public boolean isWorkspaceMember(UUID workspace, UUID actor) { return true; }
            public List<UUID> currentOrderedAssigneeIds(UUID workspace, UUID task) { return List.of(user); }
            public java.util.Optional<UUID> activeBoardId(UUID workspace, UUID task) { return java.util.Optional.of(BOARD); }
            public java.util.Optional<TaskDeadline> taskDeadline(UUID workspace, UUID task) {
                return java.util.Optional.of(new TaskDeadline(user, START));
            }
        };
        var delivery = owner.getBean(io.devflow.notification.internal.NotificationDelivery.class);
        new NotificationSplitConsumer(data, new JdbcSplitTransportStore(data, null), reads,
                NotificationApplication.phone(delivery, reads)).consume(deadlineRisk(severity), NOW.get());
        return pushedTokens();
    }

    private static SplitEventEnvelope deadlineRisk(String severity) {
        return event(UUID.randomUUID(), "risk.deadline_flagged", "ai", TASK, "{\"taskId\":\"" + TASK
                + "\",\"assigneeId\":\"" + user + "\",\"dueDate\":\"" + START + "\",\"severity\":\"" + severity
                + "\",\"reason\":\"Due in 20 hours and not started\"}");
    }

    private static SplitEventEnvelope ciFailure(UUID pipeline) {
        return event(io.devflow.common.event.CiTaskFailedEvent.idFor(pipeline, TASK), "ci.task_failed", "gitci", TASK,
                "{\"taskId\":\"" + TASK + "\",\"pipelineId\":\"" + pipeline + "\"}");
    }

    private static SplitEventEnvelope ciSummary(UUID pipeline) {
        return event(UUID.randomUUID(), "ci.failure_summarized", "ai", pipeline,
                "{\"pipelineId\":\"" + pipeline + "\",\"summary\":\"The parser rejected a date.\"}");
    }

    private static SplitEventEnvelope event(UUID id, String type, String producer, UUID aggregate, String payload) {
        Long cursor = jdbc.queryForObject("SELECT coalesce(max(last_sequence), 0) FROM split_transport_cursors "
                + "WHERE producer = ? AND aggregate_id = ?", Long.class, producer, aggregate);
        return new SplitEventEnvelope(id, type, 1, START, UUID.randomUUID(), aggregate, WORKSPACE, aggregate,
                producer, "notification", cursor + 1, payload);
    }

    private static int owned(String method, String path) {
        return status(owner, method, API + path, USER_JWT, null, true);
    }

    private static int signed(String method, String path, Instant deadline) {
        try {
            var request = HttpRequest.newBuilder(URI.create(base(owner) + API + path))
                    .header("Authorization", "Bearer " + USER_JWT).method(method, HttpRequest.BodyPublishers.noBody());
            return HTTP.send(request.headers(signature(request, method, null, deadline)).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (java.io.IOException | InterruptedException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String[] signature(HttpRequest.Builder builder, String method, String body, Instant deadline) {
        var request = builder.copy().build();
        String query = request.uri().getRawQuery();
        return RequestSignature.sign(KEY, "gateway", method,
                request.uri().getRawPath() + (query == null ? "" : "?" + query), deadline, "127.0.0.1",
                request.headers()::allValues, body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8))
                .entrySet().stream().flatMap(header -> java.util.stream.Stream.of(header.getKey(), header.getValue()))
                .toArray(String[]::new);
    }

    private static int registered(String jwt, String body) {
        return status(gateway, "POST", API + "/devices", jwt, body, false);
    }

    private static int status(ServletWebServerApplicationContext server, String method, String path, String jwt,
            String body, boolean signed) {
        try {
            var request = HttpRequest.newBuilder(URI.create(base(server) + path)).header("Authorization", "Bearer " + jwt)
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                            : HttpRequest.BodyPublishers.ofString(body));
            if (body != null) request.header("Content-Type", "application/json");
            if (signed) {
                request.headers(signature(request, method, body, Instant.now().plusSeconds(2)));
            }
            return HTTP.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (java.io.IOException | InterruptedException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static UUID insertInboxItem(UUID workspace) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO notifications(id, event_id, recipient_id, workspace_id, type, title, content) "
                + "VALUES (?, ?, ?, ?, 'task.assigned', 'Title', 'Content')", id, UUID.randomUUID(), user, workspace);
        return id;
    }

    /** Ports the preview half of {@code NotificationDeliveryPostgresIntegrationTest}. */
    @Test
    void theDigestPreviewAnswersForTheCallerOnlyAndNeverGuesses() throws Exception {
        for (int item = 0; item < 60; item++) insertOutbox();
        insertOutbox(OTHER_BOARD, OTHER_BOARD_TASK);
        jdbc.update("UPDATE notification_email_outbox SET received_at = ?", START.atOffset(ZoneOffset.UTC));
        JsonNode undecided = call("GET", API + "/digest/preview", USER_JWT, null, 200);
        assertThat(undecided.path("total").asLong()).as("no digest is switched on").isZero();

        call("PUT", API + "/preferences", USER_JWT, prefs(0, "UTC", "").replace(
                "\"MENTION\":{\"inApp\":true,\"email\":\"OFF\"}",
                "\"MENTION\":{\"inApp\":true,\"email\":\"DAILY\"}"), 200);
        var response = request(gateway, "GET", API + "/digest/preview", USER_JWT, null, null, 200);
        assertThat(response.headers().allValues("Cache-Control")).containsExactly("no-store");
        JsonNode preview = JSON.readTree(response.body());
        assertThat(preview.path("total").asLong()).as("an unreadable task does not count").isEqualTo(60);
        assertThat(preview.path("items")).hasSize(50);
        assertThat(preview.path("truncated").asBoolean()).isTrue();
        assertThat(preview.path("localDate").asText()).isEqualTo("2026-12-21");
        assertThat(preview.path("items").get(0).path("taskId").asText()).isEqualTo(TASK.toString());

        assertThat(call("GET", API + "/digest/preview", OTHER_JWT, null, 200).path("total").asLong()).isZero();
        assertThat(call("GET", API + "/digest/preview?userId=" + user, OTHER_JWT, null, 200).path("total").asLong())
                .isZero();
        for (var available : List.of(BOARD_AVAILABLE, AUTH_READS_AVAILABLE)) {
            available.set(false);
            call("GET", API + "/digest/preview", USER_JWT, null, 503);
            available.set(true);
        }
        USER_MEMBER.set(false);
        assertThat(call("GET", API + "/digest/preview", USER_JWT, null, 200).path("total").asLong()).isZero();
        assertThat(count("SELECT count(*) FROM notification_email_outbox WHERE status <> 'PENDING'"))
                .as("a preview changes nothing").isZero();

        for (int request = 0; request < 5; request++) call("GET", API + "/digest/preview", USER_JWT, null, 200);
        call("GET", API + "/digest/preview", USER_JWT, null, 429);
        call("GET", API + "/preferences", USER_JWT, null, 200);
    }

    @Test
    void withoutAMailHostNothingIsMailedAndTheCleanupStillRuns() {
        assertThat(new io.devflow.notification.internal.EmailJobs(owner).registered()).containsExactly(
                "ChatWebhookCleanup.retain", "NotificationCleanup.purge", "NotificationDeviceCleanup.purgeRevoked",
                "NotificationEmailCleanup.removeOrphans", "NotificationEmailCleanup.retain");
    }

    @Test
    void closedRoutesStayDeniedAndStartupExcludesBackgroundNotificationBeans() throws Exception {
        var routes = io.devflow.split.contract.route.AppendixDRouteMatrix.ENTRIES.stream()
                .filter(entry -> entry.owner() == io.devflow.split.contract.route.ServiceOwner.NOTIFICATION)
                .filter(entry -> entry.disposition() == io.devflow.split.contract.route.RouteDisposition.CLOSED)
                .toList();
        assertThat(routes).hasSize(1);
        for (var route : routes) {
            String path = route.pathTemplate().replace("{workspaceId}", WORKSPACE.toString())
                    .replace("{webhookId}", UUID.randomUUID().toString());
            call(route.method(), path, USER_JWT, null, 404);
            request(owner, route.method(), path, USER_JWT, null, "signed", 403);
        }
        for (String type : List.of("ChatWebhookDeliveryScheduler", "ChatWebhookEventListeners",
                "ChatWebhookOwnerJobs", "NotificationHealthController", "NotificationEventListeners",
                "NotificationWebSocketConfiguration", "NotificationWorkspaceErasure")) {
            var excluded = Class.forName("io.devflow.notification.internal." + type);
            assertThat(owner.getBeanNamesForType(excluded)).as(type).isEmpty();
        }
        assertThat(owner.getBeanNamesForType(Class.forName("io.devflow.notification.internal.NotificationController")))
                .hasSize(1);
        assertThat(owner.getBeanNamesForType(OpenEntityManagerInViewInterceptor.class)).isEmpty();
    }

    private static ServletWebServerApplicationContext start(String owner, Map<String, Object> beans, String... args) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", owner, "server.port", 0, "management.server.port", 0,
                "spring.main.banner-mode", "off"));
        app.addInitializers(ctx -> {
            var registry = ctx.getBeanFactory();
            registry.registerSingleton("ready", (java.util.function.BooleanSupplier) () -> true);
            registry.registerSingleton("onShutdown", (Runnable) () -> {});
            registry.registerSingleton("splitMeters", new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            beans.forEach(registry::registerSingleton);
            if (owner.equals("notification")) {
                NotificationApplication.registerRest(pool, registry);
            }
        });
        return (ServletWebServerApplicationContext) app.run(args);
    }

    private static String base(ServletWebServerApplicationContext context) {
        return "http://127.0.0.1:" + context.getWebServer().getPort();
    }

    private static Clock testClock() {
        return new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
            @Override public Instant instant() { return NOW.get(); }
        };
    }

    private static long count(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }

    private static void insertOutbox() {
        insertOutbox(BOARD, TASK);
    }

    private static void insertOutbox(UUID board, UUID task) {
        UUID event = UUID.randomUUID();
        jdbc.update("INSERT INTO notification_receipts(event_id, recipient_id) VALUES (?, ?)", event, user);
        jdbc.update("""
                INSERT INTO notification_email_outbox(event_id, recipient_id, workspace_id, board_id, task_id,
                  category, mode, occurred_at, correlation_id)
                VALUES (?, ?, ?, ?, ?, 'MENTION', 'DAILY', now(), ?)
                """, event, user, WORKSPACE, board, task, UUID.randomUUID());
    }

    private static ConsumerDeliveryOutcome deliver(RabbitMqSplitBroker broker, NotificationSplitConsumer consumer,
            SplitEventEnvelope event) throws Exception {
        assertThat(broker.publishMandatory(event)).isEqualTo(BrokerPublishStatus.CONFIRMED);
        return broker.consumeOne("notification", delivery -> {
            try {
                return consumer.consume(delivery, START);
            } catch (java.sql.SQLException failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    private static JsonNode call(String method, String path, String jwt, String body, int status) throws Exception {
        var response = request(gateway, method, path, jwt, body, null, status);
        return response.body().isEmpty() ? JSON.nullNode() : JSON.readTree(response.body());
    }

    private static HttpResponse<String> request(ServletWebServerApplicationContext server, String method,
            String path, String jwt, String body, String internal, int status) throws Exception {
        var uri = URI.create(base(server) + path);
        var request = HttpRequest.newBuilder(uri)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) request.header("Content-Type", "application/json");
        if (jwt != null) request.header("Authorization", "Bearer " + jwt);
        if (internal != null) {
            var headers = signature(request, method, body, Instant.now().plusSeconds(2));
            if (!internal.equals("signed")) headers[headers.length - 1] = "invalid";
            request.headers(headers);
        }
        var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s", method, uri.getRawPath()).isEqualTo(status);
        if (status >= 400) {
            assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");
        }
        return response;
    }

    private static String deviceToken(int number) {
        return "ExponentPushToken[fixturetoken000" + number + "]";
    }

    private static String device(String token, String platform, String name) {
        return """
                {"token":"%s","platform":"%s","deviceName":"%s"}
                """.formatted(token, platform, name).strip();
    }

    private static String mute(String scope, UUID target) {
        return """
                {"workspaceId":"%s","scope":"%s","targetId":"%s","muted":true}
                """.formatted(WORKSPACE, scope, target);
    }

    private static String prefs(int version, String zone, String extra) {
        return """
                {"version":%s,"zoneId":"%s","digestTime":"08:00","channels":{
                  "ASSIGNMENT":{"inApp":true,"email":"OFF"},
                  "COMMENT":{"inApp":true,"email":"OFF"},
                  "MENTION":{"inApp":true,"email":"OFF"},
                  "CI_FAILURE":{"inApp":true,"email":"OFF"},
                  "DEADLINE_RISK":{"inApp":true,"email":"OFF"}
                }%s}
                """.formatted(version, zone, extra);
    }

    private static final class TestMemberships implements MembershipReads {
        @Override public java.util.Optional<String> role(UUID user, UUID workspace) { return java.util.Optional.of("MEMBER"); }
        @Override public List<WorkspaceItem> workspaces(UUID user) { return List.of(); }
        @Override public java.util.Set<UUID> members(UUID workspace, List<UUID> users) { return java.util.Set.of(); }
    }

    private static final class TestAuth implements InternalAuthDecisionService {
        @Override
        public AuthDecisionResponse evaluate(AuthDecisionRequest request) {
            Instant now = Instant.now();
            var status = request.operation() == InternalCallerOperation.AUTH_CHECK_WRITE_ACCESS
                    ? WRITE_ACCESS.get() : SESSIONS.get();
            if (request.operation() == InternalCallerOperation.AUTH_VERIFY_SESSION
                    && request.callerService().equals("notification") && OWNER_SESSIONS.get() != null) {
                status = OWNER_SESSIONS.get();
            }
            if (status == null) {
                return null;
            }
            if (status == AuthDecisionStatus.UNAVAILABLE_DEPENDENCY) {
                return AuthDecisionResponse.unavailable(AuthDecisionResponse.CODE_DEPENDENCY_UNAVAILABLE, now);
            }
            if (status == AuthDecisionStatus.DENY_REVOKED) {
                return AuthDecisionResponse.deny(status, 401, AuthDecisionResponse.CODE_SESSION_REVOKED, now);
            }
            UUID actor = switch (request.presentedCredential()) {
                case USER_JWT -> user;
                case OTHER_JWT -> other;
                case OUTSIDER_JWT -> outsider;
                default -> null;
            };
            if (actor == null) {
                return AuthDecisionResponse.deny(AuthDecisionStatus.DENY_INVALID_IDENTITY, 401,
                        AuthDecisionResponse.CODE_UNAUTHORIZED, now);
            }
            if (request.targetWorkspaceId() != null && (status == AuthDecisionStatus.DENY_FORBIDDEN
                    || actor.equals(outsider) || (actor.equals(user) && !USER_MEMBER.get())
                    || !WORKSPACE.equals(request.targetWorkspaceId()))) {
                return AuthDecisionResponse.deny(AuthDecisionStatus.DENY_FORBIDDEN, 403,
                        AuthDecisionResponse.CODE_FORBIDDEN, now);
            }
            return AuthDecisionResponse.allow(actor, UUID.randomUUID(), 0, request.targetWorkspaceId(),
                    request.callerService(), request.assertionId(), now, now.plus(DECISION_TTL.get()));
        }

        @Override public boolean isPreboundOAuthIdentityAllowed(long id, String email) { return false; }
        @Override public void revokeSessionFamily(UUID user, UUID session) { }
        @Override public void revokeAllUserSessions(UUID user) { }
    }
}
