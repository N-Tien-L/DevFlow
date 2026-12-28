package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.devflow.notification.internal.ChatReceiver;
import io.devflow.split.contract.auth.AuthDecisionRequest;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.AuthDecisionStatus;
import io.devflow.split.contract.auth.InternalAuthDecisionService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** The five webhook routes from the gateway to a local receiver. Ports {@code ChatWebhookApiIntegrationTest}. */
@ExtendWith(OutputCaptureExtension.class)
class ChatWebhookRoutesIntegrationTest {
    private static final String SLACK_PATH = "/services/T0FIXTURE/B0FIXTURE/slack-secret-token-abcd";
    private static final String SLACK_URL = "https://hooks.slack.com" + SLACK_PATH;
    private static final String NEW_SLACK_URL = "https://hooks.slack.com/services/T0FIXTURE/B0FIXTURE/other-secret-token-wxyz";
    private static final String DISCORD_URL = "https://discord.com/api/webhooks/100/discord-secret-token-efgh";
    private static final String TEAMS_URL = "https://acme.webhook.office.com/webhookb2/teams-secret-token-ijkl";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final byte[] KEY = HexFormat.of().formatHex(UUID.randomUUID().toString()
            .getBytes(StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("devflow_notification");

    /** Token to user, and user to role per workspace. */
    private static final Map<String, UUID> USERS = new ConcurrentHashMap<>();
    private static final Map<UUID, Map<UUID, String>> ROLES = new ConcurrentHashMap<>();
    private static volatile Runnable onRoles = () -> { };
    private static volatile AuthDecisionStatus sessions = AuthDecisionStatus.ALLOW;
    private static final List<String> OPEN_TRANSACTIONS = new CopyOnWriteArrayList<>();

    @TempDir static Path temp;
    private static HikariDataSource pool;
    private static JdbcTemplate jdbc;
    private static ChatReceiver chat;
    private static ServletWebServerApplicationContext auth;
    private static ServletWebServerApplicationContext service;
    private static ServletWebServerApplicationContext gateway;
    private static ServletWebServerApplicationContext keyless;
    private static ServletWebServerApplicationContext keylessGateway;

    private final UUID workspace = UUID.randomUUID();
    private final UUID otherWorkspace = UUID.randomUUID();
    private final String owner = person("OWNER", workspace);
    private final String admin = person("ADMIN", workspace);
    private final String member = person("MEMBER", workspace);
    private final String outsider = person("OWNER", otherWorkspace);
    private final String hooks = "/api/v1/workspaces/" + workspace + "/webhooks";

    @BeforeAll
    static void start() throws Exception {
        POSTGRES.start();
        var data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        Database.configureFlyway(data, "classpath:db/migration").migrate();
        var config = new HikariConfig();
        config.setDataSource(data);
        config.setMaximumPoolSize(3);
        config.setConnectionTimeout(4000);
        pool = new HikariDataSource(config);
        Path keyFile = Files.write(temp.resolve("internal.key"), KEY);
        byte[] random = new byte[32];
        new java.security.SecureRandom().nextBytes(random);
        Path webhookKey = Files.writeString(temp.resolve("webhook.key"), Base64.getEncoder().encodeToString(random));
        chat = new ChatReceiver(temp);
        auth = start("auth", Map.of("liveAuthDecisions", new TestAuth(), "membershipReads", new TestMemberships()), keyFile);
        service = notification(keyFile, webhookKey.toString());
        gateway = start("", Map.of(), keyFile, "--devflow.split.auth-url=" + base(auth),
                "--devflow.split.notification-url=" + base(service));
        keyless = notification(keyFile, "");
        keylessGateway = start("", Map.of(), keyFile, "--devflow.split.auth-url=" + base(auth),
                "--devflow.split.notification-url=" + base(keyless));
        chat.connect(service);
        chat.connect(keyless);
    }

    @AfterAll
    static void stop() throws Exception {
        for (var context : new ServletWebServerApplicationContext[] {keylessGateway, keyless, gateway, service, auth}) {
            if (context != null) context.close();
        }
        if (pool != null) pool.close();
        if (chat != null) chat.close();
        HTTP.close();
        POSTGRES.close();
    }

    @BeforeEach
    void reset() {
        onRoles = () -> { };
        sessions = AuthDecisionStatus.ALLOW;
        chat.reset();
        OPEN_TRANSACTIONS.clear();
        jdbc.execute("TRUNCATE chat_webhook_destinations, chat_webhook_destination_events, chat_webhook_deliveries CASCADE");
    }

    @AfterEach
    void nobodyIsCalledInsideATransaction() {
        assertThat(OPEN_TRANSACTIONS).isEmpty();
    }

    @Test
    void anAdminManagesAWebhookAndNeverSeesItsUrlAgain() throws Exception {
        var answer = send(gateway, "POST", hooks, admin, body("CI alerts", "SLACK", SLACK_URL, true, "CI_FAILURE", "PR_MERGED"));
        assertThat(answer.statusCode()).isEqualTo(201);
        assertThat(answer.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        var created = JSON.readTree(answer.body());
        assertThat(created.path("maskedUrl").asText()).isEqualTo("https://hooks.slack.com/services/…/****abcd");
        assertThat(created.path("circuitBreakerState").asText()).isEqualTo("CLOSED");
        assertThat(created.path("events")).hasSize(2);
        UUID id = UUID.fromString(created.path("id").asText());
        String stored = ciphertext(id);
        assertThat(stored).startsWith("v1:1:").doesNotContain("slack");

        var list = call("GET", hooks, owner, null, 200);
        assertThat(list).hasSize(1);
        assertThat(list.get(0).path("id").asText()).isEqualTo(id.toString());

        var updated = call("PUT", hooks + "/" + id, owner, body("CI and merges", "SLACK", null, false, "PR_OPENED"), 200);
        assertThat(updated.path("label").asText()).isEqualTo("CI and merges");
        assertThat(updated.path("enabled").asBoolean()).isFalse();
        assertThat(updated.path("events")).hasSize(1);
        assertThat(ciphertext(id)).as("the address stays").isEqualTo(stored);

        call("DELETE", hooks + "/" + id, admin, null, 204);
        assertThat(count()).isZero();
        call("DELETE", hooks + "/" + id, admin, null, 404, "WEBHOOK_NOT_FOUND");
    }

    @Test
    void eachPlatformIsAcceptedAndMasked() throws Exception {
        for (var platform : Map.of("SLACK", SLACK_URL, "DISCORD", DISCORD_URL, "TEAMS", TEAMS_URL).entrySet()) {
            var created = call("POST", hooks, admin, body(platform.getKey(), platform.getKey(), platform.getValue(), true,
                    "DEADLINE_RISK"), 201);
            assertThat(created.path("maskedUrl").asText()).startsWith("https://" + URI.create(platform.getValue()).getHost())
                    .endsWith("/…/****" + platform.getValue().substring(platform.getValue().length() - 4));
        }
        assertThat(count()).isEqualTo(3);
    }

    @Test
    void membersAreRefusedAndOutsidersLearnNothing() throws Exception {
        UUID id = create("Guarded", SLACK_URL);
        String unknown = "/api/v1/workspaces/" + UUID.randomUUID() + "/webhooks";
        String body = body("Mine", "SLACK", NEW_SLACK_URL, true, "CI_FAILURE");
        for (String[] route : new String[][] {{"GET", ""}, {"POST", ""}, {"PUT", "/" + id}, {"DELETE", "/" + id},
                {"POST", "/" + id + "/test"}}) {
            String sent = route[1].endsWith("test") || !route[0].startsWith("P") ? null : body;
            call(route[0], hooks + route[1], member, sent, 403, "WORKSPACE_ADMIN_REQUIRED");
            var foreign = send(gateway, route[0], hooks + route[1], outsider, sent);
            var missing = send(gateway, route[0], unknown + route[1], outsider, sent);
            assertThat(foreign.statusCode()).isEqualTo(404);
            assertThat(JSON.readTree(foreign.body()).path("code").asText()).isEqualTo("WORKSPACE_NOT_FOUND");
            assertThat(foreign.body().replace(workspace.toString(), "")).as("a foreign workspace looks like a missing one")
                    .isEqualTo(missing.body().replace(unknown.split("/")[4], ""));
            assertThat(send(gateway, route[0], hooks + route[1], null, sent).statusCode()).isEqualTo(401);
        }
        assertThat(count()).isOne();
        assertThat(label(id)).isEqualTo("Guarded");
        assertThat(chat.posts()).isEmpty();
    }

    @Test
    void aWebhookOfAnotherWorkspaceIsNotFoundAndStaysUntouched() throws Exception {
        UUID foreign = UUID.fromString(call("POST", "/api/v1/workspaces/" + otherWorkspace + "/webhooks", outsider,
                body("Foreign", "SLACK", SLACK_URL, true, "CI_FAILURE"), 201).path("id").asText());
        String before = ciphertext(foreign);
        call("PUT", hooks + "/" + foreign, admin, body("Hijacked", "SLACK", NEW_SLACK_URL, true, "CI_FAILURE"), 404,
                "WEBHOOK_NOT_FOUND");
        call("DELETE", hooks + "/" + foreign, admin, null, 404, "WEBHOOK_NOT_FOUND");
        call("POST", hooks + "/" + foreign + "/test", admin, null, 404, "WEBHOOK_NOT_FOUND");
        assertThat(ciphertext(foreign)).isEqualTo(before);
        assertThat(label(foreign)).isEqualTo("Foreign");
        assertThat(call("GET", hooks, admin, null, 200)).isEmpty();
        assertThat(chat.posts()).isEmpty();
    }

    @Test
    void anInvalidRequestIsRefusedWithoutEchoingIt() throws Exception {
        for (String body : List.of(
                body("Leaky", "SLACK", SLACK_URL, true, "CI_FAILURE").replace("}", ",\"surprise\":\"value\"}"),
                body("Bad platform", "MATTERMOST", SLACK_URL, true, "CI_FAILURE"),
                body("Bad event", "SLACK", SLACK_URL, true, "CI_SUCCESS"),
                body("", "SLACK", SLACK_URL, true), "{\"label\":\"Broken\",")) {
            var refused = send(gateway, "POST", hooks, admin, body);
            assertThat(refused.statusCode()).isEqualTo(400);
            assertThat(JSON.readTree(refused.body()).path("code").asText()).isEqualTo("INVALID_WEBHOOK_REQUEST");
            assertThat(refused.body()).doesNotContain("secret-token");
        }
        assertThat(count()).isZero();
    }

    @Test
    void aLabelIsUsedOnceAndAWorkspaceHasTenWebhooks() throws Exception {
        create("Deploys", SLACK_URL);
        call("POST", hooks, admin, body("deploys ", "DISCORD", DISCORD_URL, true, "PR_OPENED"), 400, "INVALID_WEBHOOK_REQUEST");
        call("POST", "/api/v1/workspaces/" + otherWorkspace + "/webhooks", outsider,
                body("Deploys", "TEAMS", TEAMS_URL, true, "CI_FAILURE"), 201);
        for (int index = 1; index < 10; index++) create("Alerts " + index, SLACK_URL);
        call("POST", hooks, admin, body("One too many", "SLACK", SLACK_URL, true, "CI_FAILURE"), 400,
                "INVALID_WEBHOOK_REQUEST");
        assertThat(count()).isEqualTo(11);
    }

    /** A double click, or a client that repeats a request after losing the answer. */
    @Test
    void theSameRequestAtTheSameTimeStoresOneWebhook() throws Exception {
        String body = body("Twice", "SLACK", SLACK_URL, true, "CI_FAILURE");
        Callable<Integer> create = () -> send(gateway, "POST", hooks, admin, body).statusCode();
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var codes = threads.invokeAll(List.of(create, create, create)).stream().map(done -> done.resultNow()).toList();
            assertThat(codes).containsOnlyOnce(201).allMatch(code -> code == 201 || code == 400 || code == 409);
        }
        assertThat(count()).isOne();
    }

    @Test
    void managingAndTestingHaveTheirOwnLimits() throws Exception {
        UUID id = create("Limits", SLACK_URL);
        for (int call = 0; call < 10; call++) call("POST", hooks + "/" + id + "/test", admin, null, 200);
        var limited = send(gateway, "POST", hooks + "/" + id + "/test", admin, null);
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
        assertThat(JSON.readTree(limited.body()).path("code").asText()).isEqualTo("NOTIFICATION_RATE_LIMITED");
        for (int call = 0; call < 29; call++) call("GET", hooks, admin, null, 200);
        call("GET", hooks, admin, null, 429, "NOTIFICATION_RATE_LIMITED");
        call("GET", hooks, owner, null, 200);
        assertThat(chat.posts()).hasSize(10);
    }

    // Test message -----------------------------------------------------------------------------------------------

    @Test
    void aTestMessageReportsWhatTheReceiverSaid() throws Exception {
        UUID id = create("Test target", SLACK_URL);
        var sent = call("POST", hooks + "/" + id + "/test", admin, null, 200);
        assertThat(sent.path("success").asBoolean()).isTrue();
        assertThat(sent.path("httpStatus").asInt()).isEqualTo(200);
        assertThat(chat.posts()).singleElement().satisfies(post -> {
            assertThat(post.path()).isEqualTo(SLACK_PATH);
            assertThat(post.body()).contains("Checkout team");
        });

        chat.answer(SLACK_PATH, 500);
        var failed = call("POST", hooks + "/" + id + "/test", admin, null, 200);
        assertThat(failed.path("success").asBoolean()).isFalse();
        assertThat(failed.path("httpStatus").asInt()).isEqualTo(500);
        assertThat(failed.toString()).doesNotContain("secret-token");

        chat.answer(SLACK_PATH, 200);
        call("PUT", hooks + "/" + id, admin, body("Test target", "SLACK", null, false, "CI_FAILURE"), 200);
        assertThat(call("POST", hooks + "/" + id + "/test", admin, null, 200).path("success").asBoolean())
                .as("a disabled webhook can be tested").isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_webhook_deliveries", Long.class)).isZero();
    }

    /** The person gets an answer from Notification, not a timeout of the gateway. */
    @Test
    void aTestMessageToAReceiverThatHangsEndsBeforeTheGatewayGivesUp() throws Exception {
        UUID id = create("Slow", SLACK_URL);
        chat.hold(SLACK_PATH);
        Instant start = Instant.now();
        var failed = call("POST", hooks + "/" + id + "/test", admin, null, 200);
        assertThat(failed.path("success").asBoolean()).isFalse();
        assertThat(Duration.between(start, Instant.now())).isBetween(Duration.ofSeconds(3), Duration.ofSeconds(10));
    }

    @Test
    void aTestMessageIsNotSentWhenTheNameNowLeadsInside() throws Exception {
        UUID id = create("Rebound", SLACK_URL);
        chat.lookup(() -> "169.254.169.254");
        assertThat(call("POST", hooks + "/" + id + "/test", admin, null, 200).path("success").asBoolean()).isFalse();
        assertThat(chat.posts()).isEmpty();
    }

    // Changes ----------------------------------------------------------------------------------------------------

    @Test
    void disablingCancelsWhatIsWaiting() throws Exception {
        UUID id = create("Queued", SLACK_URL);
        queued(id, "PENDING", null);
        queued(id, "PROCESSING", null);
        queued(id, "PROCESSING", "posting");
        call("PUT", hooks + "/" + id, admin, body("Queued", "SLACK", null, false, "CI_FAILURE"), 200);
        call("PUT", hooks + "/" + id, admin, body("Queued", "SLACK", null, true, "CI_FAILURE"), 200);
        assertThat(deliveries()).as("only the message that is leaving goes on, for the last time")
                .containsExactlyInAnyOrder("CANCELLED cancelled", "CANCELLED cancelled", "PROCESSING posting_last");
    }

    /** Waiting messages are already in the format of the old platform. */
    @Test
    void movingToAnotherPlatformCancelsWhatIsWaiting() throws Exception {
        UUID id = create("Moved", SLACK_URL);
        queued(id, "PENDING", null);
        queued(id, "PROCESSING", null);
        call("PUT", hooks + "/" + id, admin, body("Moved", "DISCORD", DISCORD_URL, true, "CI_FAILURE"), 200);
        assertThat(deliveries()).containsOnly("CANCELLED cancelled").hasSize(2);
    }

    /** Pasting a new address is how a leaked one is replaced, so the queue stays. */
    @Test
    void aNewAddressOnTheSamePlatformKeepsWhatIsWaiting() throws Exception {
        UUID id = create("Rotated", SLACK_URL);
        queued(id, "PENDING", null);
        call("PUT", hooks + "/" + id, admin, body("Rotated", "SLACK", NEW_SLACK_URL, true, "CI_FAILURE"), 200);
        assertThat(deliveries()).containsExactly("PENDING -");
    }

    private void queued(UUID webhook, String status, String outcome) {
        jdbc.update("""
                INSERT INTO chat_webhook_deliveries(id, destination_id, workspace_id, event_id, event_type, correlation_id,
                    payload, status, attempts, next_attempt_at, last_outcome)
                VALUES (?, ?, ?, ?, 'ci.task_failed', ?, '{}', ?, 0, now(), ?)
                """, UUID.randomUUID(), webhook, workspace, UUID.randomUUID(), UUID.randomUUID(), status, outcome);
    }

    private static List<String> deliveries() {
        return jdbc.queryForList("SELECT status || ' ' || coalesce(last_outcome, '-') FROM chat_webhook_deliveries",
                String.class);
    }

    @Test
    void aRefusedAddressKeepsTheStoredOneAndAValidOneReplacesIt() throws Exception {
        UUID id = create("Rotate", SLACK_URL);
        String original = ciphertext(id);
        var refused = call("PUT", hooks + "/" + id, admin, body("Rotate", "SLACK", "https://evil.fixture.test/hooks/x", true,
                "CI_FAILURE"), 400, "WEBHOOK_TARGET_BLOCKED");
        assertThat(refused.toString()).doesNotContain("evil.fixture.test");
        // Another platform without a new address has to accept the stored host.
        call("PUT", hooks + "/" + id, admin, body("Rotate", "DISCORD", null, true, "CI_FAILURE"), 400, "WEBHOOK_TARGET_BLOCKED");
        assertThat(ciphertext(id)).isEqualTo(original);

        var changed = call("PUT", hooks + "/" + id, admin, body("Rotate", "SLACK", NEW_SLACK_URL, true, "CI_FAILURE"), 200);
        assertThat(changed.path("maskedUrl").asText()).endsWith("****wxyz");
        assertThat(ciphertext(id)).isNotEqualTo(original);
        assertThat(call("POST", hooks + "/" + id + "/test", admin, null, 200).path("success").asBoolean()).isTrue();
        assertThat(chat.posts()).singleElement().satisfies(post -> assertThat(post.path()).endsWith("wxyz"));
    }

    @Test
    void onlyAKnownHostWithPublicAddressesIsStored() throws Exception {
        for (String url : List.of("http://hooks.slack.com/services/x", "https://hooks.slack.com:8443/services/x",
                "https://user@hooks.slack.com/services/x", "https://127.0.0.1/services/x", "https://[::1]/services/x",
                "https://hooks.slack.com.evil.test/services/x", "https://notification:8080/services/x")) {
            call("POST", hooks, admin, body("Refused", "SLACK", url, true, "CI_FAILURE"), 400, "WEBHOOK_TARGET_BLOCKED");
        }
        for (String address : List.of("10.0.0.5", "127.0.0.1", "169.254.169.254", "224.0.0.1", "::1", "fd00::1", "fe80::1",
                "::ffff:192.168.1.1")) {
            chat.lookup(() -> address);
            call("POST", hooks, admin, body("Refused", "SLACK", SLACK_URL, true, "CI_FAILURE"), 400, "WEBHOOK_TARGET_BLOCKED");
        }
        assertThat(count()).isZero();
        assertThat(chat.posts()).isEmpty();
    }

    // Auth -------------------------------------------------------------------------------------------------------

    /** The name lookup can take seconds, so the role is asked again right before the address is stored. */
    @Test
    void aRoleThatEndsDuringTheRequestStopsTheWrite() throws Exception {
        UUID id = create("Kept", SLACK_URL);
        String before = ciphertext(id);
        String body = body("Late", "SLACK", NEW_SLACK_URL, true, "CI_FAILURE");
        for (String[] route : new String[][] {{"POST", hooks}, {"PUT", hooks + "/" + id}}) {
            ROLES.get(USERS.get(admin)).put(workspace, "ADMIN");
            chat.lookup(() -> {
                ROLES.get(USERS.get(admin)).put(workspace, "MEMBER");
                return ChatReceiver.PUBLIC_ADDRESS;
            });
            call(route[0], route[1], admin, body, 403, "WORKSPACE_ADMIN_REQUIRED");
        }
        assertThat(count()).isOne();
        assertThat(ciphertext(id)).isEqualTo(before);
    }

    @Test
    void withoutAnAnswerFromAuthNothingIsReadOrWritten() throws Exception {
        UUID id = create("Kept", SLACK_URL);
        String body = body("Late", "SLACK", NEW_SLACK_URL, true, "CI_FAILURE");
        for (int answers = 0; answers < 2; answers++) {
            int allowed = answers;
            for (String[] route : new String[][] {{"POST", ""}, {"PUT", "/" + id}, {"DELETE", "/" + id}, {"GET", ""}}) {
                if (allowed == 1 && !route[0].startsWith("P")) continue;  // These ask once.
                var asked = new AtomicInteger();
                onRoles = () -> {
                    if (asked.getAndIncrement() >= allowed) throw new IllegalStateException("Auth is down");
                };
                call(route[0], hooks + route[1], admin, route[0].startsWith("P") ? body : null, 503);
            }
        }
        onRoles = () -> { };
        sessions = AuthDecisionStatus.DENY_REVOKED;
        call("GET", hooks, admin, null, 401);
        call("POST", hooks, admin, body, 401);
        sessions = AuthDecisionStatus.ALLOW;
        assertThat(count()).isOne();
        assertThat(label(id)).isEqualTo("Kept");
        assertThat(chat.posts()).isEmpty();
    }

    @Test
    void authAndTheNameServerAreAskedOutsideATransaction() throws Exception {
        onRoles = () -> noteOpenTransactions("roles");
        chat.lookup(() -> {
            noteOpenTransactions("name lookup");
            return ChatReceiver.PUBLIC_ADDRESS;
        });
        chat.onPost(() -> noteOpenTransactions("post"));
        UUID id = create("Outside", SLACK_URL);
        call("GET", hooks, admin, null, 200);
        call("PUT", hooks + "/" + id, admin, body("Outside", "SLACK", NEW_SLACK_URL, true, "CI_FAILURE"), 200);
        call("PUT", hooks + "/" + id, admin, body("Outside 2", "SLACK", null, true, "CI_FAILURE"), 200);
        call("POST", hooks + "/" + id + "/test", admin, null, 200);
        call("DELETE", hooks + "/" + id, admin, null, 204);
        // The check itself runs after every test.
    }

    // Key and secrecy --------------------------------------------------------------------------------------------

    @Test
    void withoutAKeyTheFeatureSaysSoAndTheRestWorks() throws Exception {
        UUID id = create("Stored", SLACK_URL);
        String before = ciphertext(id);
        String withUrl = body("Stored", "SLACK", NEW_SLACK_URL, true, "CI_FAILURE");
        for (var refused : List.of(send(keylessGateway, "POST", hooks, admin, withUrl.replace("Stored", "New")),
                send(keylessGateway, "PUT", hooks + "/" + id, admin, withUrl),
                send(keylessGateway, "POST", hooks + "/" + id + "/test", admin, null))) {
            assertThat(refused.statusCode()).isEqualTo(503);
            assertThat(JSON.readTree(refused.body()).path("code").asText()).isEqualTo("WEBHOOK_SECRET_STORAGE_UNAVAILABLE");
        }
        assertThat(ciphertext(id)).isEqualTo(before);
        assertThat(send(keylessGateway, "GET", hooks, admin, null).body()).contains("****abcd");
        assertThat(send(keylessGateway, "PUT", hooks + "/" + id, admin, body("Renamed", "SLACK", null, false, "PR_OPENED"))
                .statusCode()).isEqualTo(200);
        assertThat(label(id)).isEqualTo("Renamed");
        assertThat(send(keylessGateway, "GET", "/api/v1/notifications", admin, null).statusCode()).isEqualTo(200);
        assertThat(send(keylessGateway, "DELETE", hooks + "/" + id, admin, null).statusCode()).isEqualTo(204);
        assertThat(chat.posts()).isEmpty();
    }

    @Test
    void theAddressAppearsInNoAnswerLogLineOrMetric(CapturedOutput output) throws Exception {
        UUID id = create("Leak check", SLACK_URL);
        var answers = new StringBuilder();
        answers.append(send(gateway, "GET", hooks, admin, null).body());
        answers.append(send(gateway, "POST", hooks + "/" + id + "/test", admin, null).body());
        chat.answer(SLACK_PATH, 302);
        answers.append(send(gateway, "POST", hooks + "/" + id + "/test", admin, null).body());
        chat.lookup(() -> "10.0.0.1");
        answers.append(send(gateway, "POST", hooks + "/" + id + "/test", admin, null).body());
        answers.append(send(gateway, "PUT", hooks + "/" + id, admin, body("Leak", "SLACK", SLACK_URL, true, "CI_FAILURE")).body());
        answers.append(send(gateway, "PUT", hooks + "/" + id, admin, body("Leak", "NOPE", SLACK_URL, true, "CI_FAILURE")).body());
        onRoles = () -> {
            throw new IllegalStateException("Auth is down");
        };
        answers.append(send(gateway, "PUT", hooks + "/" + id, admin, body("Leak", "SLACK", SLACK_URL, true, "CI_FAILURE")).body());
        var meters = service.getBean(io.micrometer.core.instrument.MeterRegistry.class).getMeters().stream()
                .map(meter -> meter.getId().toString()).toList();
        assertThat(meters).anyMatch(meter -> meter.contains("webhook"));
        for (String text : List.of(answers.toString(), output.getAll(), String.join("\n", meters))) {
            assertThat(text).doesNotContain("secret-token", "T0FIXTURE", ciphertext(id));
        }
    }

    // Fixture ----------------------------------------------------------------------------------------------------

    private static String person(String role, UUID workspace) {
        String jwt = "fixture." + UUID.randomUUID().toString().replace("-", "") + ".jwt";
        UUID user = UUID.randomUUID();
        USERS.put(jwt, user);
        ROLES.put(user, new ConcurrentHashMap<>(Map.of(workspace, role)));
        return jwt;
    }

    private UUID create(String label, String url) throws Exception {
        return UUID.fromString(call("POST", hooks, admin, body(label, "SLACK", url, true, "CI_FAILURE"), 201).path("id")
                .asText());
    }

    private static String body(String label, String platform, String url, boolean enabled, String... events) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("label", label);
        body.put("platform", platform);
        if (url != null) body.put("url", url);
        body.put("events", List.of(events));
        body.put("enabled", enabled);
        return JSON.writeValueAsString(body);
    }

    private static JsonNode call(String method, String path, String jwt, String body, int status, String code) throws Exception {
        var answer = call(method, path, jwt, body, status);
        assertThat(answer.path("code").asText()).as("%s %s", method, path).isEqualTo(code);
        return answer;
    }

    private static JsonNode call(String method, String path, String jwt, String body, int status) throws Exception {
        var answer = send(gateway, method, path, jwt, body);
        assertThat(answer.statusCode()).as("%s %s: %s", method, path, answer.body()).isEqualTo(status);
        if (status >= 400) {
            assertThat(answer.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");
        }
        return answer.body().isEmpty() ? JSON.nullNode() : JSON.readTree(answer.body());
    }

    private static HttpResponse<String> send(ServletWebServerApplicationContext server, String method, String path, String jwt,
            String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base(server) + path)).timeout(Duration.ofSeconds(20))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) request.header("Content-Type", "application/json");
        if (jwt != null) request.header("Authorization", "Bearer " + jwt);
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String ciphertext(UUID id) {
        return jdbc.queryForObject("SELECT url_ciphertext FROM chat_webhook_destinations WHERE id = ?", String.class, id);
    }

    private static String label(UUID id) {
        return jdbc.queryForObject("SELECT label FROM chat_webhook_destinations WHERE id = ?", String.class, id);
    }

    private static long count() {
        return jdbc.queryForObject("SELECT count(*) FROM chat_webhook_destinations", Long.class);
    }

    /** Waits first, so that a transaction around the call has been idle for a while. */
    private static void noteOpenTransactions(String during) {
        try {
            Thread.sleep(200);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
        Long open = jdbc.queryForObject("""
                SELECT count(*) FROM pg_stat_activity
                WHERE datname = current_database() AND pid <> pg_backend_pid() AND state = 'idle in transaction'
                  AND state_change < clock_timestamp() - interval '150 milliseconds'
                """, Long.class);
        if (open != 0) OPEN_TRANSACTIONS.add(during);
    }

    private static ServletWebServerApplicationContext notification(Path keyFile, String webhookKeyFile) {
        return start("notification", Map.of("notificationClock", Clock.systemUTC()), keyFile,
                "--devflow.split.auth-url=" + base(auth),
                "--devflow.split.auth-reads-url=http://127.0.0.1:1", "--devflow.split.board-reads-url=http://127.0.0.1:1",
                "--devflow.notification.webhooks.key-file=" + webhookKeyFile,
                "--devflow.notification.webhooks.poll-ms=86400000",
                "--devflow.notification.webhooks.retention-cron=0 0 0 29 2 *",
                "--devflow.notification.email.orphan-cleanup-cron=0 0 0 29 2 *");
    }

    private static ServletWebServerApplicationContext start(String owner, Map<String, Object> beans, Path keyFile,
            String... args) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", owner, "server.port", 0, "management.server.port", 0,
                "spring.main.banner-mode", "off", "devflow.split.internal-secret-file", keyFile.toString()));
        app.addInitializers(ctx -> {
            var registry = ctx.getBeanFactory();
            registry.registerSingleton("ready", (BooleanSupplier) () -> true);
            registry.registerSingleton("onShutdown", (Runnable) () -> { });
            registry.registerSingleton("splitMeters", new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            beans.forEach(registry::registerSingleton);
            if (owner.equals("notification")) NotificationApplication.registerRest(pool, registry);
        });
        return (ServletWebServerApplicationContext) app.run(args);
    }

    private static String base(ServletWebServerApplicationContext context) {
        return "http://127.0.0.1:" + context.getWebServer().getPort();
    }

    private static final class TestMemberships implements MembershipReads {
        @Override
        public Optional<String> role(UUID user, UUID workspace) {
            return Optional.ofNullable(ROLES.getOrDefault(user, Map.of()).get(workspace));
        }

        @Override
        public List<WorkspaceItem> workspaces(UUID user) {
            onRoles.run();
            return ROLES.getOrDefault(user, Map.of()).entrySet().stream()
                    .map(role -> new WorkspaceItem(role.getKey(), "Checkout team", role.getValue())).toList();
        }

        @Override
        public Set<UUID> members(UUID workspace, List<UUID> users) {
            return Set.of();
        }
    }

    private static final class TestAuth implements InternalAuthDecisionService {
        @Override
        public AuthDecisionResponse evaluate(AuthDecisionRequest request) {
            Instant now = Instant.now();
            if (sessions == AuthDecisionStatus.DENY_REVOKED) {
                return AuthDecisionResponse.deny(sessions, 401, AuthDecisionResponse.CODE_SESSION_REVOKED, now);
            }
            UUID actor = USERS.get(request.presentedCredential());
            if (actor == null) {
                return AuthDecisionResponse.deny(AuthDecisionStatus.DENY_INVALID_IDENTITY, 401,
                        AuthDecisionResponse.CODE_UNAUTHORIZED, now);
            }
            return AuthDecisionResponse.allow(actor, UUID.randomUUID(), 0, request.targetWorkspaceId(),
                    request.callerService(), request.assertionId(), now, now.plusSeconds(1));
        }

        @Override
        public boolean isPreboundOAuthIdentityAllowed(long id, String email) {
            return false;
        }

        @Override
        public void revokeSessionFamily(UUID userId, UUID sessionId) {
        }

        @Override
        public void revokeAllUserSessions(UUID userId) {
        }
    }
}
