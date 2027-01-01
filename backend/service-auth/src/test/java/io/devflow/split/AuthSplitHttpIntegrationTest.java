package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.devflow.auth.internal.antiabuse.MxLookup;
import io.devflow.auth.internal.security.PersonalAccessTokenAuthenticationFilter;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.auth.internal.security.StompSessionCloser;
import io.devflow.auth.internal.verification.VerificationCleanupJob;
import io.devflow.split.contract.route.AppendixDRouteMatrix;
import io.devflow.split.contract.route.RouteDisposition;
import io.devflow.split.contract.route.ServiceOwner;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

@ExtendWith(OutputCaptureExtension.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AuthSplitHttpIntegrationTest {
    private static final String AUTH = "/api/v1/auth";
    private static final String MFA_EMAIL = "split-mfa@example.test";
    private static final String OAUTH_EMAIL = "split-github@example.test";
    private static final long PREBOUND_GITHUB = 9083421;
    private static final String MOBILE_REDIRECT = "devflow://oauth/github/callback";
    private static final String TURNSTILE_TOKEN = UUID.randomUUID().toString();
    private static final String EMAIL = "split-auth@example.test";
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final String NEW_PASSWORD = "SplitA9-" + UUID.randomUUID();
    private static final String NO_MX_DOMAIN = "no-mail.example.test";
    private static final List<String> RECOVERY_ROUTES = List.of("/register", "/verify-email",
            "/resend-verification", "/forgot-password", "/reset-password");
    private static final FakeSmtpServer SMTP = new FakeSmtpServer();
    private static final AtomicBoolean SITEVERIFY_DOWN = new AtomicBoolean();
    private static final AtomicInteger OPEN_TRANSACTIONS = new AtomicInteger();
    /** The active boards that Board knows, by workspace. */
    private static final Map<UUID, UUID> BOARDS = new ConcurrentHashMap<>();
    private static final List<String> BOARD_READS = new CopyOnWriteArrayList<>();
    private static final AtomicReference<BoardState> BOARD_STATE = new AtomicReference<>(BoardState.UP);
    /** What Board recorded, by workspace, for the combined audit log. */
    private static final Map<UUID, List<BoardAuditRow>> BOARD_AUDIT = new ConcurrentHashMap<>();
    /** Runs before each page of Board rows is answered. */
    private static final AtomicReference<Runnable> ON_AUDIT_READ = new AtomicReference<>(() -> {});
    private static final AtomicInteger HELD_CONNECTIONS = new AtomicInteger();
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Deletes the own account, also with access to MCP. */
    private static final UUID LEAVER = UUID.randomUUID();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(2)).build();
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("postgres");

    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7").withExposedPorts(6379);
    private static final Map<String, Long> GITHUB_CODES = new ConcurrentHashMap<>();
    private static final Map<String, Long> GITHUB_TOKENS = new ConcurrentHashMap<>();
    private static final Map<String, String> GITHUB_CHALLENGES = new ConcurrentHashMap<>();
    private static final Map<Long, String> GITHUB_EMAILS = new ConcurrentHashMap<>(Map.of(
            PREBOUND_GITHUB, OAUTH_EMAIL, 9083422L, "split-link@example.test"));
    private static final java.util.Set<Long> GITHUB_UNVERIFIED = ConcurrentHashMap.newKeySet();
    private static final java.util.concurrent.atomic.AtomicLong NEXT_GITHUB =
            new java.util.concurrent.atomic.AtomicLong(9_100_000);
    private static final Map<String, String> CLIENT_STATES = new ConcurrentHashMap<>();
    private static final AtomicReference<String> VERIFIED_ADDRESS = new AtomicReference<>();

    @TempDir static Path temp;
    private static HikariDataSource pool;
    private static final String MCP_EMAIL = "split-mcp@example.test";
    /** The only account of these tests that MCP_APPROVED_USERS names. */
    private static UUID mcpUser;
    private static JdbcTemplate jdbc;
    private static HttpServer provider;
    private static HttpServer boardOwner;
    private static byte[] gatewayKey;
    private static UUID workspace;
    private static String[] authArguments;
    private static ServletWebServerApplicationContext owner;
    private static ServletWebServerApplicationContext gateway;
    private static boolean erasurePaused;

    @BeforeAll
    static void startSplitHttp() throws Exception {
        POSTGRES.start();
        REDIS.start();
        POSTGRES.copyFileToContainer(MountableFile.forHostPath("../../scripts/split/provision.sh", 0755),
                "/provision.sh");
        String rolePassword = UUID.randomUUID().toString();
        var provisioned = POSTGRES.execInContainer("sh", "-ec", """
                mkdir -p /run/secrets
                echo "$POSTGRES_PASSWORD" > /run/secrets/admin
                for owner in auth board gitci ai notification; do
                  for kind in migration runtime; do echo "$1" > /run/secrets/${owner}_$kind; done
                done
                export PGHOST=localhost PGPASSWORD="$POSTGRES_PASSWORD"
                /provision.sh
                """, "test", rolePassword);
        assertEquals(0, provisioned.getExitCode(), "database role provisioning failed");
        String url = "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432)
                + "/devflow_auth";
        var migration = new DriverManagerDataSource(url, "auth_migration", rolePassword);
        Database.configureFlyway(migration, "classpath:db/migration").migrate();
        var config = new HikariConfig();
        var runtime = new DriverManagerDataSource(url, "auth_runtime", rolePassword);
        var dbProperties = new Properties();
        dbProperties.setProperty("logServerErrorDetail", "false");
        runtime.setConnectionProperties(dbProperties);
        config.setDataSource(runtime);
        config.setMaximumPoolSize(4);
        pool = new HikariDataSource(config);
        jdbc = new JdbcTemplate(pool);
        assertEquals("auth_runtime", jdbc.queryForObject("SELECT current_user", String.class));
        UUID passwordUser = activeUser(EMAIL, PASSWORD);
        activeUser(MFA_EMAIL, PASSWORD);
        activeUser("split-link@example.test", PASSWORD);
        activeUser("split-password@example.test", PASSWORD);
        UUID gitHubUser = activeUser(OAUTH_EMAIL, null);
        jdbc.update("""
                INSERT INTO user_identities(user_id, provider, provider_user_id, linked_at)
                VALUES (?, 'GITHUB', ?, now())
                """, gitHubUser, Long.toString(PREBOUND_GITHUB));
        workspace = jdbc.queryForObject("""
                INSERT INTO workspaces(name, slug, owner_id, default_board_id)
                VALUES ('Auth Workspace', 'auth-workspace', ?, ?) RETURNING id
                """, UUID.class, passwordUser, UUID.randomUUID());
        jdbc.update("INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, 'OWNER')",
                workspace, passwordUser);

        mcpUser = activeUser(MCP_EMAIL, PASSWORD);
        startProvider();
        String providerUrl = "http://127.0.0.1:" + provider.getAddress().getPort();
        gatewayKey = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
        Path keyFile = Files.write(temp.resolve("internal.key"), gatewayKey);
        boardOwner = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        boardOwner.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        ScopedReads.registerHandler(boardOwner, "board", gatewayKey, AuthSplitHttpIntegrationTest::boardRead);
        boardOwner.start();
        var keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Path privateKey = Files.write(temp.resolve("auth-private.der"), keyPair.getPrivate().getEncoded());
        Path publicKey = Files.write(temp.resolve("auth-public.der"), keyPair.getPublic().getEncoded());
        byte[] mfa = new byte[32];
        new SecureRandom().nextBytes(mfa);
        authArguments = new String[]{
                "--MCP_APPROVED_USERS=" + LEAVER + "," + mcpUser,
                "--DEVFLOW_SPLIT_JWT_KEY_ID=integration-test",
                "--DEVFLOW_SPLIT_JWT_PRIVATE_KEY_FILE=" + privateKey,
                "--DEVFLOW_SPLIT_JWT_PUBLIC_KEY_FILE=" + publicKey,
                "--REDIS_HOST=" + REDIS.getHost(), "--REDIS_PORT=" + REDIS.getMappedPort(6379),
                "--devflow.split.internal-secret-file=" + keyFile,
                "--devflow.split.board-reads-url=http://127.0.0.1:" + boardOwner.getAddress().getPort(),
                "--devflow.oauth.github.enabled=true", "--devflow.oauth.github.client-id=split-test",
                "--devflow.oauth.github.client-secret=" + UUID.randomUUID(),
                "--devflow.oauth.github.token-url=" + providerUrl + "/token",
                "--devflow.oauth.github.api-base-url=" + providerUrl,
                "--devflow.turnstile.enabled=true",
                "--devflow.turnstile.siteverify-url=" + providerUrl + "/siteverify",
                "--devflow.turnstile.secret-key=" + UUID.randomUUID(),
                "--devflow.verification.frontend-base-url=https://split.example.test",
                "--devflow.auth.mfa.active-key=test",
                "--devflow.auth.mfa.keys=test=" + Base64.getEncoder().encodeToString(mfa),
                "--devflow.jwt.refresh-reuse-grace=PT0S",
                "--devflow.auth.mail.host=127.0.0.1", "--devflow.auth.mail.port=" + SMTP.port(),
                "--devflow.auth.mail.starttls=false",
                // Quick retries, and a breaker that one test's outage cannot open for the next.
                "--resilience4j.retry.instances.verificationEmail.wait-duration=50ms",
                "--resilience4j.retry.instances.passwordResetEmail.wait-duration=50ms",
                "--resilience4j.retry.instances.invitationEmail.wait-duration=50ms",
                "--resilience4j.circuitbreaker.instances.invitationEmail.sliding-window-size=100",
                "--resilience4j.circuitbreaker.instances.invitationEmail.minimum-number-of-calls=100",
                "--resilience4j.circuitbreaker.instances.verificationEmail.sliding-window-size=100",
                "--resilience4j.circuitbreaker.instances.verificationEmail.minimum-number-of-calls=100",
                "--resilience4j.circuitbreaker.instances.passwordResetEmail.sliding-window-size=100",
                "--resilience4j.circuitbreaker.instances.passwordResetEmail.minimum-number-of-calls=100"};
        owner = start("auth", authArguments);
        // The tests run the jobs themselves. A timer would change rows or borrow a connection at any moment.
        owner.getBeansOfType(org.springframework.scheduling.config.ScheduledTaskHolder.class).values()
                .forEach(holder -> holder.getScheduledTasks().forEach(task -> task.cancel(false)));
        gateway = start("", "--devflow.split.internal-secret-file=" + keyFile,
                "--devflow.split.auth-url=" + base(owner));
    }

    @AfterAll
    static void stopSplitHttp() throws IOException {
        if (gateway != null) gateway.close();
        if (owner != null) owner.close();
        if (pool != null) pool.close();
        if (provider != null) provider.stop(0);
        if (boardOwner != null) boardOwner.stop(0);
        SMTP.close();
        REDIS.stop();
        POSTGRES.stop();
    }

    @BeforeEach
    void resetOutsideServices() {
        SMTP.reset();
        SMTP.onMessage(AuthSplitHttpIntegrationTest::recordOpenTransactions);
        SITEVERIFY_DOWN.set(false);
        OPEN_TRANSACTIONS.set(0);
        BOARD_STATE.set(BoardState.UP);
        BOARD_READS.clear();
        ON_AUDIT_READ.set(() -> {});
        HELD_CONNECTIONS.set(0);
    }

    /**
     * For a test that compares all rows or counts the borrowed connections. The workers poll every second, and they
     * retry for ever what earlier tests deleted, because no service confirms an erasure here.
     */
    private static void pauseErasure() throws Exception {
        erasurePaused = true;
        owner.getBean(ErasureJobs.class).close();
        for (Thread worker : Thread.getAllStackTraces().keySet()) {
            if (!worker.getName().startsWith("erasure-")) continue;
            worker.join(Duration.ofSeconds(30));
            assertFalse(worker.isAlive(), worker.getName() + " is still running");
        }
    }

    @AfterEach
    void resumeErasure() {
        if (erasurePaused) owner.getBean(ErasureJobs.class).start();
        erasurePaused = false;
    }

    @BeforeEach
    void clearRateLimits() {
        owner.getBean(RateLimiterService.class).clearAll();
    }

    @Test
    void passwordLoginIssuesLiveTokensAndRotationReuseAndLogoutRevokeThem(CapturedOutput output) throws Exception {
        var login = login();
        assertEquals(200, request(gateway, "GET", AUTH + "/me", login.access(), null).statusCode());
        assertEquals(200, internalSession(login.access()).statusCode());
        assertEquals(401, internalSession(login.refresh()).statusCode());

        var refreshed = credentials(request(gateway, "POST", AUTH + "/refresh", null,
                Map.of("refreshToken", login.refresh())));
        assertFalse(refreshed.refresh().equals(login.refresh()), "refresh token must rotate");
        assertEquals(200, request(gateway, "GET", AUTH + "/me", refreshed.access(), null).statusCode());
        assertEquals(401, request(gateway, "POST", AUTH + "/refresh", null,
                Map.of("refreshToken", login.refresh())).statusCode());
        assertEquals(401, request(gateway, "GET", AUTH + "/me", refreshed.access(), null).statusCode());
        assertEquals(401, internalSession(refreshed.access()).statusCode());

        var second = login();
        assertEquals(204, request(gateway, "POST", AUTH + "/logout", null,
                Map.of("refreshToken", second.refresh())).statusCode());
        assertEquals(401, request(gateway, "GET", AUTH + "/me", second.access(), null).statusCode());
        assertEquals(401, internalSession(second.access()).statusCode());
        for (var tokens : new Credentials[]{login, refreshed, second}) {
            assertFalse(output.getAll().contains(tokens.access()), "access token appeared in logs");
            assertFalse(output.getAll().contains(tokens.refresh()), "refresh token appeared in logs");
        }
    }

    @Test
    void protectedRoutesHonorLiveSessionAndWorkspaceScope() throws Exception {
        var caller = login();
        var other = login();
        var third = login();
        var sessions = request(gateway, "GET", AUTH + "/me/sessions?limit=20", caller.access(), null);
        assertEquals(200, sessions.statusCode());
        var rows = JSON.readTree(sessions.body()).path("sessions");
        String otherId = rows.get(0).path("sessionId").asText();
        if (rows.get(0).path("current").asBoolean()) otherId = rows.get(1).path("sessionId").asText();
        assertFalse(otherId.isBlank(), "response lacks a server-issued session ID");
        assertEquals(204, request(gateway, "DELETE", AUTH + "/me/sessions/" + otherId,
                caller.access(), null).statusCode());
        var afterSingleRevoke = List.of(request(gateway, "GET", AUTH + "/me", other.access(), null).statusCode(),
                request(gateway, "GET", AUTH + "/me", third.access(), null).statusCode());
        assertTrue(afterSingleRevoke.containsAll(List.of(401, 200)), "one other session must remain active");
        assertEquals(204, request(gateway, "DELETE", AUTH + "/me/sessions", caller.access(), null).statusCode());
        assertEquals(401, request(gateway, "GET", AUTH + "/me", other.access(), null).statusCode());
        assertEquals(401, request(gateway, "GET", AUTH + "/me", third.access(), null).statusCode());
        assertEquals(200, request(gateway, "GET", AUTH + "/me", caller.access(), null).statusCode());
        assertEquals(200, request(gateway, "PATCH", AUTH + "/me", caller.access(),
                Map.of("fullName", "Updated Test Name")).statusCode());
        assertEquals(200, request(gateway, "GET", AUTH + "/workspaces", caller.access(), null).statusCode());
        assertEquals(200, request(gateway, "GET", AUTH + "/workspaces/" + workspace + "/members?q=Updated",
                caller.access(), null).statusCode());

        String settings = "/api/v1/workspaces/" + workspace + "/settings";
        var own = request(gateway, "GET", settings, caller.access(), null);
        assertEquals(200, own.statusCode());
        assertTrue(JSON.readTree(own.body()).path("defaultBoardId").isNull()
                || JSON.readTree(own.body()).path("defaultBoardId").isMissingNode());
        var outsider = credentials(request(gateway, "POST", AUTH + "/login", null, loginBody("split-link@example.test")));
        for (String target : List.of(settings, "/api/v1/workspaces/" + UUID.randomUUID() + "/settings")) {
            assertEquals(403, request(gateway, "GET", target, outsider.access(), null).statusCode());
        }
    }

    @Test
    void theMembersReadDecidesAboutEveryRequestedUser() {
        UUID owning = activeUser("members-owner@example.test", null);
        UUID member = activeUser("members-member@example.test", null);
        UUID inactive = activeUser("members-inactive@example.test", null);
        UUID outsider = activeUser("members-outsider@example.test", null);
        UUID unknown = UUID.randomUUID();
        UUID asked = jdbc.queryForObject(
                "INSERT INTO workspaces(name, slug, owner_id) VALUES ('Members', 'members-read', ?) RETURNING id",
                UUID.class, owning);
        for (UUID user : List.of(owning, member, inactive)) {
            jdbc.update("INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, ?)",
                    asked, user, user.equals(owning) ? "OWNER" : "MEMBER");
        }
        jdbc.update("UPDATE users SET status = 'PENDING_VERIFICATION' WHERE id = ?", inactive);

        String answer = AuthApplication.ownerRead(jdbc, new AuthMembershipReads(pool), new String[] {
            "", "reads", "notification", "1790000000", "members", asked.toString(),
            String.join(",", List.of(member, outsider, inactive, unknown, owning).stream().map(UUID::toString).toList())
        });

        assertEquals(List.of(member + ":true", outsider + ":false", inactive + ":false", unknown + ":false",
                owning + ":true"), answer.lines().toList());

        // For cleanup only: an account that is not active still owns its settings.
        assertEquals(List.of(member + ":true", outsider + ":false", inactive + ":true", unknown + ":false"),
                AuthApplication.ownerRead(jdbc, new AuthMembershipReads(pool), new String[] {
                    "", "reads", "notification", "1790000000", "known-members", asked.toString(),
                    String.join(",", List.of(member, outsider, inactive, unknown).stream().map(UUID::toString).toList())
                }).lines().toList());
    }

    @Test
    void aDeletedWorkspaceIsReportedAsMissing() {
        UUID owning = activeUser("exists-owner@example.test", null);
        UUID asked = jdbc.queryForObject(
                "INSERT INTO workspaces(name, slug, owner_id) VALUES ('Exists', 'exists-read', ?) RETURNING id",
                UUID.class, owning);
        java.util.function.Supplier<String> exists = () -> AuthApplication.ownerRead(jdbc, new AuthMembershipReads(pool),
                new String[] {"", "reads", "notification", "1790000000", "workspace", asked.toString()});
        assertEquals("true", exists.get());
        jdbc.update("DELETE FROM workspaces WHERE id = ?", asked);
        assertEquals("false", exists.get());
    }

    /** Ports {@code onlyActiveVerifiedAccountsHaveADeliveryAddress}. */
    @Test
    void onlyActiveVerifiedAccountsHaveADeliveryAddress() {
        UUID active = activeUser("mailed-active@example.test", null);
        UUID pending = activeUser("mailed-pending@example.test", null);
        UUID unverified = activeUser("mailed-unverified@example.test", null);
        jdbc.update("UPDATE users SET status = 'PENDING_VERIFICATION' WHERE id = ?", pending);
        jdbc.update("UPDATE users SET email_verified_at = NULL WHERE id = ?", unverified);
        java.util.function.Function<UUID, String> address = user -> AuthApplication.ownerRead(jdbc,
                new AuthMembershipReads(pool),
                new String[] {"", "reads", "notification", "1790000000", "email", user.toString()});
        assertEquals("mailed-active@example.test", address.apply(active));
        assertEquals("", address.apply(pending));
        assertEquals("", address.apply(unverified));
        assertEquals("", address.apply(UUID.randomUUID()));
    }

    @Test
    void boardAloneCanReadDisplayNamesWithinTheActorsLiveWorkspace() throws Exception {
        var session = login();
        UUID member = activeUser("names-member@example.test", null);
        UUID outsider = activeUser("names-outsider@example.test", null);
        UUID foreignWorkspace = jdbc.queryForObject("""
                INSERT INTO workspaces(name, slug, owner_id)
                VALUES ('Foreign Names Workspace', 'foreign-names-workspace', ?) RETURNING id
                """, UUID.class, outsider);
        jdbc.update("INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, 'OWNER')",
                foreignWorkspace, outsider);
        jdbc.update("INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, 'MEMBER')",
                workspace, member);
        jdbc.update("UPDATE users SET full_name = 'Board Name' WHERE id = ?", member);
        UUID unverified = activeUser("names-unverified@example.test", null);
        jdbc.update("INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, 'MEMBER')",
                workspace, unverified);
        jdbc.update("UPDATE users SET status = 'PENDING_VERIFICATION' WHERE id = ?", unverified);
        String path = "/internal/auth/workspaces/" + workspace + "/names/" + member + "," + outsider + "," + unverified;

        assertEquals(403, request(owner, "GET", path, session.access(), null).statusCode());
        assertEquals(403, request(owner, "GET", path, session.access(), null,
                signed("gitci", "GET", path, session.access(), null, null)).statusCode());
        assertEquals(404, request(gateway, "GET", path, session.access(), null).statusCode());
        var allowed = request(owner, "GET", path, session.access(), null,
                signed("board", "GET", path, session.access(), null, null));
        assertEquals(200, allowed.statusCode());
        assertEquals("no-store", allowed.headers().firstValue("Cache-Control").orElseThrow());
        JsonNode names = JSON.readTree(allowed.body()).path("names");
        assertEquals(3, names.size());
        assertEquals("Board Name", names.path(member.toString()).asText());
        assertTrue(names.path(outsider.toString()).isNull());
        assertTrue(names.path(unverified.toString()).isNull());

        var forged = new HashMap<>(signed("board", "GET", path, session.access(), null, null));
        forged.put(RequestSignature.SIGNATURE, "invalid");
        assertEquals(403, request(owner, "GET", path, session.access(), null, forged).statusCode());
        String foreign = "/internal/auth/workspaces/" + foreignWorkspace + "/names/" + outsider;
        assertEquals(403, request(owner, "GET", foreign, session.access(), null,
                signed("board", "GET", foreign, session.access(), null, null)).statusCode());
        String prefix = "/internal/auth/workspaces/" + workspace + "/names/";
        String oversized = prefix + String.join(",", java.util.Collections.nCopies(101, member.toString()));
        assertEquals(400, request(owner, "GET", oversized, session.access(), null,
                signed("board", "GET", oversized, session.access(), null, null)).statusCode());

        jdbc.update("DELETE FROM workspace_members WHERE workspace_id = ? AND user_id = ?", workspace, member);
        var afterRemoval = request(owner, "GET", path, session.access(), null,
                signed("board", "GET", path, session.access(), null, null));
        assertEquals(200, afterRemoval.statusCode());
        assertTrue(JSON.readTree(afterRemoval.body()).path("names").path(member.toString()).isNull());
    }

    @Test
    void aiReadsMemberNamesButNeverAnEmailShapedOne() throws Exception {
        var session = login();
        UUID named = activeUser("ai-names-member@example.test", null);
        UUID emailShaped = activeUser("ai-names-shaped@example.test", null);
        for (UUID user : List.of(named, emailShaped)) {
            jdbc.update("INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, 'MEMBER')",
                    workspace, user);
        }
        jdbc.update("UPDATE users SET full_name = 'Plain Name' WHERE id = ?", named);
        jdbc.update("UPDATE users SET full_name = 'someone@example.test' WHERE id = ?", emailShaped);
        String path = "/internal/auth/workspaces/" + workspace + "/names/" + named + "," + emailShaped;

        var answer = request(owner, "GET", path, session.access(), null,
                signed("ai", "GET", path, session.access(), null, null));

        assertEquals(200, answer.statusCode(), answer.body());
        JsonNode names = JSON.readTree(answer.body()).path("names");
        assertEquals("Plain Name", names.path(named.toString()).asText());
        assertTrue(names.path(emailShaped.toString()).isNull());
        for (UUID user : List.of(named, emailShaped)) {
            jdbc.update("DELETE FROM workspace_members WHERE workspace_id = ? AND user_id = ?", workspace, user);
        }
    }

    @Test
    void changingPasswordRevokesPriorSessionsAndKeepsTheNewFamilyUsable() throws Exception {
        String email = "split-password@example.test";
        var prior = credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(email)));
        var other = credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(email)));
        String nextPassword = "SplitA9-" + UUID.randomUUID();
        var result = credentials(request(gateway, "POST", AUTH + "/change-password", prior.access(),
                Map.of("currentPassword", PASSWORD, "newPassword", nextPassword)));
        assertEquals(401, request(gateway, "GET", AUTH + "/me", prior.access(), null).statusCode());
        assertEquals(401, request(gateway, "GET", AUTH + "/me", other.access(), null).statusCode());
        assertEquals(200, request(gateway, "GET", AUTH + "/me", result.access(), null).statusCode());
        assertEquals(401, request(gateway, "POST", AUTH + "/login", null, loginBody(email)).statusCode());
        credentials(request(gateway, "POST", AUTH + "/login", null,
                Map.of("email", email, "password", nextPassword, "turnstileToken", TURNSTILE_TOKEN)));
    }

    @Test
    void webOAuthForwardsBindingCookieAndHandsOffToARealSession(CapturedOutput output) throws Exception {
        var start = request(gateway, "POST", AUTH + "/oauth/github/authorize", null, null);
        assertEquals(200, start.statusCode());
        String binding = cookie(start, "devflow_oauth_binding", "SameSite=Lax", "/api/v1/auth/oauth/github");
        var callback = callback(start, PREBOUND_GITHUB, Map.of("Cookie", binding));
        assertEquals("no-referrer", callback.headers().firstValue("Referrer-Policy").orElse(""));
        String handoff = cookie(callback, "devflow_oauth_handoff", "SameSite=Strict", "/api/v1/auth/oauth/exchange");
        String code = field(URI.create(location(callback)).getRawFragment(), "code");
        assertEquals(400, request(gateway, "POST", AUTH + "/oauth/exchange", null, Map.of("code", code)).statusCode());
        var tokens = credentials(request(gateway, "POST", AUTH + "/oauth/exchange", null, Map.of("code", code),
                Map.of("Cookie", handoff)));
        assertEquals(200, request(gateway, "GET", AUTH + "/me", tokens.access(), null).statusCode());
        assertFalse(output.getAll().contains(code), "web handoff appeared in logs");
        assertFalse(output.getAll().contains(tokens.access()), "access token appeared in logs");
    }

    @Test
    void webOAuthReauthAndGitHubMfaEnrollmentKeepTheirCookieAndOriginBinding() throws Exception {
        var providers = request(gateway, "GET", AUTH + "/providers", null, null);
        assertEquals(200, providers.statusCode());
        assertTrue(JSON.readTree(providers.body()).path("github").path("enabled").asBoolean());

        String verifier = newVerifier();
        String handoff = mobileCode(callback(mobileStart("LOGIN", verifier, null), PREBOUND_GITHUB, Map.of()));
        var signedIn = credentials(request(gateway, "POST", AUTH + "/oauth/mobile/exchange", null,
                proof(handoff, verifier)));
        assertEquals(200, request(gateway, "GET", AUTH + "/me/sign-in-methods", signedIn.access(), null).statusCode());
        assertEquals(200, request(gateway, "GET", AUTH + "/me/mfa", signedIn.access(), null).statusCode());

        var start = request(gateway, "POST", AUTH + "/oauth/github/reauth", signedIn.access(), null);
        assertEquals(200, start.statusCode());
        String binding = cookie(start, "devflow_oauth_binding", "SameSite=Lax", "/api/v1/auth/oauth/github");
        var callback = callback(start, PREBOUND_GITHUB, Map.of("Cookie", binding));
        assertFalse(field(URI.create(location(callback)).getRawFragment(), "reauth").isBlank(),
                "missing web reauthentication proof");

        String enrollment = AUTH + "/me/mfa/enrollment";
        var startEnrollment = request(gateway, "POST", enrollment + "/github/authorize", signedIn.access(), null);
        assertEquals(200, startEnrollment.statusCode());
        String mfaBinding = cookie(startEnrollment, "devflow_oauth_binding", "SameSite=Lax",
                "/api/v1/auth/oauth/github");
        var mfaCallback = callback(startEnrollment, PREBOUND_GITHUB, Map.of("Cookie", mfaBinding));
        String mfaProof = cookie(mfaCallback, "devflow_mfa_enrollment", "SameSite=Strict", enrollment);
        assertEquals(401, request(gateway, "POST", enrollment, signedIn.access(), Map.of(),
                Map.of("Origin", "https://different.example.test", "Cookie", mfaProof)).statusCode());
        assertEquals(200, request(gateway, "POST", enrollment, signedIn.access(), Map.of(),
                Map.of("Origin", "https://split.example.test", "Cookie", mfaProof)).statusCode());
    }

    @Test
    void mobilePkceLoginAndReauthRequireBindingAndTheSameSignedInUser(CapturedOutput output) throws Exception {
        String verifier = newVerifier();
        var start = mobileStart("LOGIN", verifier, null);
        var callback = callback(start, PREBOUND_GITHUB, Map.of());
        assertTrue(callback.headers().allValues("Set-Cookie").isEmpty());
        String code = mobileCode(callback);
        assertEquals(400, request(gateway, "POST", AUTH + "/oauth/mobile/exchange", null,
                proof(code, newVerifier())).statusCode());
        var signedIn = credentials(request(gateway, "POST", AUTH + "/oauth/mobile/exchange", null, proof(code, verifier)));
        assertEquals(200, request(gateway, "GET", AUTH + "/me", signedIn.access(), null).statusCode());

        var outsider = login();
        String confirmation = mobileCode(callback(mobileStart("REAUTH", verifier, signedIn.access()),
                PREBOUND_GITHUB, Map.of()));
        String complete = AUTH + "/oauth/mobile/complete";
        assertEquals(401, request(gateway, "POST", complete, null, proof(confirmation, verifier)).statusCode());
        assertEquals(400, request(gateway, "POST", complete, outsider.access(), proof(confirmation, verifier)).statusCode());
        assertEquals(400, request(gateway, "POST", complete, signedIn.access(),
                proof(confirmation, newVerifier())).statusCode());
        var reauth = request(gateway, "POST", complete, signedIn.access(), proof(confirmation, verifier));
        assertEquals(200, reauth.statusCode());
        var reauthBody = JSON.readTree(reauth.body());
        assertEquals("REAUTH", reauthBody.path("intent").asText());
        String grant = reauthBody.path("reauthToken").asText();
        assertFalse(grant.isBlank(), "reauth grant is missing");
        assertEquals(400, request(gateway, "POST", complete, signedIn.access(), proof(confirmation, verifier)).statusCode());

        var completions = owner.getBean(io.devflow.auth.internal.oauth.MobileOAuthCompletionService.class);
        var principal = session(signedIn);
        String unused = mobileCode(callback(mobileStart("REAUTH", verifier, signedIn.access()), PREBOUND_GITHUB, Map.of()));
        var otherVersion = io.devflow.auth.internal.security.UserPrincipal.fromAccessJwt(principal.getId(),
                principal.getEmail(), principal.getTokenVersion() + 1, principal.getSessionId());
        assertEquals("OAUTH_HANDOFF_INVALID", refusedCompletion(completions, otherVersion, unused, verifier));
        assertEquals(204, request(gateway, "POST", AUTH + "/logout", null,
                Map.of("refreshToken", signedIn.refresh())).statusCode());
        // As if the filter had passed just before the sign-out.
        assertEquals("SESSION_INACTIVE", refusedCompletion(completions, principal, unused, verifier));
        for (String secret : List.of(verifier, code, confirmation, grant, signedIn.access(), signedIn.refresh())) {
            assertFalse(output.getAll().contains(secret), "OAuth credential appeared in logs");
        }
    }

    @Test
    void mobileLinkRefusesAnIdentityOwnedByAnotherAccountAndCreatesNoAccount() throws Exception {
        var caller = credentials(request(gateway, "POST", AUTH + "/login", null,
                loginBody("split-link@example.test")));
        int users = count("SELECT count(*) FROM users");
        int families = count("SELECT count(*) FROM auth_session_families");
        String verifier = newVerifier();
        String complete = AUTH + "/oauth/mobile/complete";
        String elsewhere = mobileCode(callback(mobileStart("LINK", verifier, caller.access()), PREBOUND_GITHUB, Map.of()));
        assertEquals(409, request(gateway, "POST", complete, caller.access(), proof(elsewhere, verifier)).statusCode());

        String stranger = mobileCode(callback(mobileStart("LINK", verifier, caller.access()), 9083425, Map.of()));
        var refused = request(gateway, "POST", complete, caller.access(), proof(stranger, verifier));
        assertEquals(400, refused.statusCode());
        assertEquals("GITHUB_EMAIL_UNVERIFIED", JSON.readTree(refused.body()).path("code").asText());
        assertEquals(0, count("SELECT count(*) FROM user_identities WHERE provider_user_id='9083425'"));

        long newIdentity = 9083422;
        String code = mobileCode(callback(mobileStart("LINK", verifier, caller.access()), newIdentity, Map.of()));
        var otherSession = credentials(request(gateway, "POST", AUTH + "/login", null,
                loginBody("split-link@example.test")));
        assertEquals(400, request(gateway, "POST", complete, otherSession.access(), proof(code, verifier)).statusCode(),
                "another session of the same account confirmed the link");
        assertEquals(0, count("SELECT count(*) FROM user_identities WHERE provider_user_id='9083422'"));
        var linked = request(gateway, "POST", complete, caller.access(), proof(code, verifier));
        assertEquals(200, linked.statusCode());
        assertEquals("LINK", JSON.readTree(linked.body()).path("intent").asText());
        assertEquals(1, count("SELECT count(*) FROM user_identities WHERE provider_user_id='9083422'"));
        assertEquals(users, count("SELECT count(*) FROM users"));
        assertEquals(families + 1, count("SELECT count(*) FROM auth_session_families"), "only the second sign-in");
    }

    @Test
    void aConfirmationDiesWithTheSessionThatStartedIt() throws Exception {
        var caller = credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(EMAIL)));
        var principal = session(caller);
        String verifier = newVerifier();
        GITHUB_EMAILS.put(9083426L, EMAIL);
        String code = mobileCode(callback(mobileStart("LINK", verifier, caller.access()), 9083426, Map.of()));
        assertEquals(204, request(gateway, "POST", AUTH + "/logout", null,
                Map.of("refreshToken", caller.refresh())).statusCode());
        assertEquals(401, request(gateway, "POST", AUTH + "/oauth/mobile/complete", caller.access(),
                proof(code, verifier)).statusCode());
        // The same call after its filter had already passed: the account lock still sees the revocation.
        var completions = owner.getBean(io.devflow.auth.internal.oauth.MobileOAuthCompletionService.class);
        assertEquals("SESSION_INACTIVE", refusedCompletion(completions, principal, code, verifier));
        assertEquals(0, count("SELECT count(*) FROM user_identities WHERE provider_user_id='9083426'"));
    }

    private static String refusedCompletion(io.devflow.auth.internal.oauth.MobileOAuthCompletionService completions,
            io.devflow.auth.internal.security.UserPrincipal session, String code, String verifier) {
        return org.junit.jupiter.api.Assertions.assertThrows(
                io.devflow.auth.internal.exception.AuthProblemException.class,
                () -> completions.complete(session, code, verifier)).getCode();
    }

    private static io.devflow.auth.internal.security.UserPrincipal session(Credentials credentials) throws Exception {
        var claims = JSON.readTree(Base64.getUrlDecoder().decode(credentials.access().split("\\.")[1]));
        return io.devflow.auth.internal.security.UserPrincipal.fromAccessJwt(
                UUID.fromString(claims.path("sub").asText()), claims.path("email").asText(),
                claims.path("tv").asInt(), UUID.fromString(claims.path("sid").asText()));
    }

    /** The gateway repeats this decision for open sockets, so every change here also ends a quiet socket. */
    @Test
    void unlinkingGitHubAndANewTokenVersionEndTheLiveSession() throws Exception {
        var session = login();
        UUID caller = session(session).getId();
        jdbc.update("DELETE FROM user_identities WHERE user_id = ? AND provider = 'GITHUB'", caller);
        jdbc.update("""
                INSERT INTO user_identities(user_id, provider, provider_user_id, linked_at)
                VALUES (?, 'GITHUB', '9083499', CURRENT_TIMESTAMP)
                """, caller);
        assertEquals(200, request(gateway, "GET", AUTH + "/me", session.access(), null).statusCode());
        owner.getBean(io.devflow.auth.internal.oauth.GitHubIdentityService.class).unlink(caller);
        assertEquals("AUTH_SESSION_REVOKED", refusal(session.access()));

        var next = login();
        jdbc.update("UPDATE users SET token_version = token_version + 1 WHERE id = ?", caller);
        assertEquals("AUTH_SESSION_REVOKED", refusal(next.access()));
    }

    @Test
    void refusedTokensKeepTheirReasonThroughTheGateway() throws Exception {
        var session = login();
        assertEquals("AUTH_INVALID_TOKEN", refusal(forged(session.access())));
        assertEquals(204, request(gateway, "POST", AUTH + "/logout", null,
                Map.of("refreshToken", session.refresh())).statusCode());
        assertEquals("AUTH_SESSION_REVOKED", refusal(session.access()));
        assertEquals("AUTHENTICATION_REQUIRED", refusal(null));
    }

    private static String forged(String access) {
        int signature = access.lastIndexOf('.') + 1;
        return access.substring(0, signature) + (access.charAt(signature) == 'A' ? "B" : "A")
                + access.substring(signature + 1);
    }

    private static String refusal(String access) throws Exception {
        var answer = request(gateway, "GET", AUTH + "/me", access, null);
        assertEquals(401, answer.statusCode());
        return JSON.readTree(answer.body()).path("code").asText();
    }

    @Test
    void mfaEnrollmentAndChallengeUseRealRecoveryCodesAndEnforceAccountLockout(CapturedOutput output) throws Exception {
        var tokens = credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(MFA_EMAIL)));
        var start = request(gateway, "POST", AUTH + "/me/mfa/enrollment", tokens.access(),
                Map.of("password", PASSWORD));
        assertEquals(200, start.statusCode());
        var enrollment = JSON.readTree(start.body());
        String key = enrollment.path("manualKey").asText();
        String otp = totp(key, Instant.now());
        var confirm = request(gateway, "POST", AUTH + "/me/mfa/enrollment/confirm", tokens.access(),
                Map.of("enrollmentId", enrollment.path("enrollmentId").asText(), "code", otp));
        assertEquals(200, confirm.statusCode());
        String recovery = JSON.readTree(confirm.body()).path("recoveryCodes").get(0).asText();
        assertEquals(401, request(gateway, "GET", AUTH + "/me", tokens.access(), null).statusCode());

        String challenge = loginChallenge();
        int families = count("SELECT count(*) FROM auth_session_families");
        var verified = credentials(verifyMfa(challenge, recovery));
        assertEquals(200, request(gateway, "GET", AUTH + "/me", verified.access(), null).statusCode());
        assertEquals(families + 1, count("SELECT count(*) FROM auth_session_families"));
        assertEquals(401, verifyMfa(challenge, recovery).statusCode());

        var rotation = request(gateway, "POST", AUTH + "/me/mfa/recovery-codes/replace", verified.access(),
                Map.of("code", totp(key, Instant.now().plusSeconds(30))));
        assertEquals(200, rotation.statusCode());
        String newRecovery = JSON.readTree(rotation.body()).path("recoveryCodes").get(0).asText();
        assertFalse(newRecovery.equals(recovery), "recovery code was not replaced");
        String unusedOld = JSON.readTree(confirm.body()).path("recoveryCodes").get(1).asText();
        String another = loginChallenge();
        assertEquals(401, verifyMfa(another, unusedOld).statusCode(), "an unused old code survived");

        for (int attempt = 1; attempt < 9; attempt++) {
            if (attempt == 5) {
                another = loginChallenge();
            }
            assertEquals(401, verifyMfa(another, "invalid").statusCode());
        }
        var locked = verifyMfa(loginChallenge(), "invalid");
        assertEquals(429, locked.statusCode());
        assertTrue(locked.headers().firstValue("Retry-After").isPresent());
        for (String secret : List.of(challenge, key, recovery, newRecovery, verified.access(), verified.refresh())) {
            assertFalse(output.getAll().contains(secret), "MFA credential appeared in logs");
        }
    }

    @Test
    void aProfileWriteWaitingOnALockRollsBackWhenTheGatewayDeadlinePasses() throws Exception {
        var session = login();
        String uri = AUTH + "/me";
        String original = jdbc.queryForObject("SELECT full_name FROM users WHERE email = ?", String.class, EMAIL);
        try (Connection lock = pool.getConnection();
                var statement = lock.prepareStatement("SELECT id FROM users WHERE email = ? FOR UPDATE")) {
            lock.setAutoCommit(false);
            statement.setString(1, EMAIL);
            statement.executeQuery().close();

            Instant deadline = Instant.now().plusSeconds(2);
            var update = Map.of("fullName", "This update must roll back");
            var request = httpRequest(owner, "PATCH", uri, session.access(), update,
                    signed("gateway", "PATCH", uri, session.access(), update, deadline));
            var pending = HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString());
            try {
                assertTrue(waitForRowLock(deadline), "request did not reach the profile transaction in time");
                while (Instant.now().isBefore(deadline)) {
                    Thread.sleep(25);
                }
            } finally {
                lock.rollback();
            }
            assertEquals(503, pending.get(6, TimeUnit.SECONDS).statusCode());
        }
        assertEquals(original, jdbc.queryForObject("SELECT full_name FROM users WHERE email = ?", String.class, EMAIL));
    }

    private static boolean waitForRowLock(Instant deadline) throws InterruptedException {
        while (Instant.now().isBefore(deadline)) {
            if (count("""
                    SELECT count(*) FROM pg_stat_activity
                    WHERE usename = current_user AND wait_event_type = 'Lock' AND query LIKE '%for%update%'
                    """) > 0) {
                return true;
            }
            Thread.sleep(25);
        }
        return false;
    }

    // --- Registration, email verification and password recovery (slice W3.1) ---

    @Test
    void registrationNeedsTheEmailedLinkBeforeTheFirstSignIn(CapturedOutput output) throws Exception {
        String email = newEmail();
        String chosen = newPassword();
        var registered = register(gateway, email, Map.of());
        assertEquals(201, registered.statusCode());
        assertEquals("no-store", registered.headers().firstValue("Cache-Control").orElse(""));
        assertEquals("PENDING_VERIFICATION", JSON.readTree(registered.body()).path("status").asText());
        assertTrue(JSON.readTree(registered.body()).path("accessToken").isMissingNode());
        String token = verificationToken(email, 1);
        assertTrue(SMTP.to(email).getFirst().text().contains("https://split.example.test/verify-email?token="));
        assertEquals(0, OPEN_TRANSACTIONS.get(), "an outside call ran inside a database transaction");

        // The password typed at sign-up opens nothing until the owner of the mailbox confirms.
        var early = request(gateway, "POST", AUTH + "/login", null, signIn(email, NEW_PASSWORD));
        assertEquals(403, early.statusCode());
        assertEquals("EMAIL_NOT_VERIFIED", code(early));
        assertEquals(200, verifyEmail(token, chosen).statusCode());
        assertEquals(401, request(gateway, "POST", AUTH + "/login", null, signIn(email, NEW_PASSWORD)).statusCode());
        var session = credentials(request(gateway, "POST", AUTH + "/login", null, signIn(email, chosen)));
        assertEquals(200, request(gateway, "GET", AUTH + "/me", session.access(), null).statusCode());

        var reused = verifyEmail(token, newPassword());
        assertEquals(400, reused.statusCode());
        assertEquals("VERIFICATION_TOKEN_INVALID", code(reused));
        assertEquals(1, SMTP.to(email).size());
        assertEquals(0, count("SELECT count(*) FROM verification_tokens WHERE token_hash = '" + token + "'"),
                "the raw token was stored");
        for (String secret : List.of(token, email, chosen, NEW_PASSWORD, session.access(), session.refresh())) {
            assertFalse(output.getAll().contains(secret), "a token, address or password appeared in logs");
        }
    }

    @Test
    void knownPendingAndUnknownAddressesGetTheSameAnswerWithoutWaitingForMail() throws Exception {
        String active = newEmail();
        activeUser(active, PASSWORD);
        String pending = newEmail();
        jdbc.update("INSERT INTO users(email, full_name) VALUES (?, 'Pending')", pending);
        String unknown = newEmail();
        SMTP.delay(3_000);
        var answers = new HashMap<String, java.util.Set<String>>();
        for (String email : List.of(active, pending, unknown)) {
            for (String route : List.of("/register", "/resend-verification", "/forgot-password")) {
                clearRateLimits();
                long started = System.nanoTime();
                var answer = request(gateway, "POST", AUTH + route, null, registration(email));
                assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 2_500,
                        route + " waited for the mail server");
                answers.computeIfAbsent(route, ignored -> new java.util.HashSet<>()).add(answer.statusCode()
                        + answer.body().replace(email, "<email>") + answer.headers().map().keySet());
            }
        }
        answers.forEach((route, distinct) -> assertEquals(1, distinct.size(), route + " tells accounts apart"));
        assertEquals(1, count("SELECT count(*) FROM users WHERE email = '" + active + "'"));

        // The active owner hears of the sign-up attempt and gets a reset link. The others get links that verify.
        awaitMail(active, 2);
        assertTrue(SMTP.to(active).stream().noneMatch(mail -> mail.text().contains("/verify-email")));
        assertEquals(1, SMTP.to(active).stream().filter(mail -> mail.text().contains("/reset-password")).count());
        awaitMail(pending, 2);
        awaitMail(unknown, 2);
        assertTrue(java.util.stream.Stream.of(pending, unknown).flatMap(email -> SMTP.to(email).stream())
                .allMatch(mail -> mail.text().contains("/verify-email")));
    }

    @Test
    void simultaneousRegistrationsOfOneAddressCreateOneAccountAndOneOpenLink() throws Exception {
        String email = newEmail();
        var calls = new java.util.ArrayList<java.util.concurrent.CompletableFuture<HttpResponse<String>>>();
        for (int i = 0; i < 3; i++) {
            calls.add(HTTP.sendAsync(httpRequest(gateway, "POST", AUTH + "/register", null, registration(email),
                    Map.of()), HttpResponse.BodyHandlers.ofString()));
        }
        for (var call : calls) {
            assertEquals(201, call.get(12, TimeUnit.SECONDS).statusCode());
        }
        assertEquals(1, count("SELECT count(*) FROM users WHERE email = '" + email + "'"));
        assertEquals(1, openTokens(email, "EMAIL_VERIFICATION"));
    }

    @Test
    void botAndDomainChecksRunBeforeAnyDatabaseWork() throws Exception {
        int users = count("SELECT count(*) FROM users");
        int tokens = count("SELECT count(*) FROM verification_tokens");
        for (String route : List.of("/register", "/forgot-password")) {
            var body = new HashMap<>(registration(EMAIL));
            body.remove("turnstileToken");
            var missing = request(gateway, "POST", AUTH + route, null, body);
            assertEquals(400, missing.statusCode(), route);
            assertEquals("BOT_CHALLENGE_FAILED", code(missing));
            body.put("turnstileToken", "rejected-by-the-provider");
            var failed = request(gateway, "POST", AUTH + route, null, body);
            assertEquals(400, failed.statusCode(), route);
            assertEquals("BOT_CHALLENGE_FAILED", code(failed));
            SITEVERIFY_DOWN.set(true);
            var unavailable = request(gateway, "POST", AUTH + route, null, registration(EMAIL));
            SITEVERIFY_DOWN.set(false);
            assertEquals(503, unavailable.statusCode(), route);
            assertEquals("BOT_PROTECTION_UNAVAILABLE", code(unavailable));
        }
        clearRateLimits();
        var disposable = register(gateway, "someone@mailinator.com", Map.of());
        assertEquals(400, disposable.statusCode());
        assertEquals("DISPOSABLE_EMAIL", code(disposable));
        var undeliverable = register(gateway, "someone@" + NO_MX_DOMAIN, Map.of());
        assertEquals(400, undeliverable.statusCode());
        assertEquals("EMAIL_DOMAIN_UNDELIVERABLE", code(undeliverable));
        assertEquals(users, count("SELECT count(*) FROM users"));
        assertEquals(tokens, count("SELECT count(*) FROM verification_tokens"));
        assertTrue(SMTP.to(EMAIL).isEmpty());
        assertEquals(0, OPEN_TRANSACTIONS.get(), "an outside call ran inside a database transaction");
    }

    @Test
    void expiredReusedSupersededAndForeignTokensChangeNothing() throws Exception {
        String email = newEmail();
        UUID user = activeUser(email, PASSWORD);
        String before = passwordHash(user);
        String superseded = resetToken(email, 1);
        String current = resetToken(email, 2);
        // An account has at most one open reset link, so the expired one belongs to somebody else.
        String expired = storeToken(activeUser(newEmail(), PASSWORD), "PASSWORD_RESET", "-1 minute", null);
        String used = storeToken(user, "PASSWORD_RESET", "10 minutes", "now()");
        String verification = storeToken(user, "EMAIL_VERIFICATION", "10 minutes", null);
        String expiredVerification = storeToken(user, "EMAIL_VERIFICATION", "-1 minute", null);

        for (String token : List.of(superseded, used, verification, newOpaqueCode())) {
            var refused = resetPassword(token, newPassword());
            assertEquals(400, refused.statusCode());
            assertEquals("RESET_TOKEN_INVALID", code(refused));
        }
        var late = resetPassword(expired, newPassword());
        assertEquals(410, late.statusCode());
        assertEquals("RESET_TOKEN_EXPIRED", code(late));
        for (String token : List.of(current, newOpaqueCode())) {
            var refused = verifyEmail(token, newPassword());
            assertEquals(400, refused.statusCode());
            assertEquals("VERIFICATION_TOKEN_INVALID", code(refused));
        }
        var lateVerification = verifyEmail(expiredVerification, newPassword());
        assertEquals(410, lateVerification.statusCode());
        assertEquals("VERIFICATION_TOKEN_EXPIRED", code(lateVerification));
        var tooLong = resetPassword(current, "Aa1" + "é".repeat(35));
        assertEquals(400, tooLong.statusCode());
        assertEquals("VALIDATION_FAILED", code(tooLong));
        assertEquals(before, passwordHash(user));

        assertEquals(200, resetPassword(current, newPassword()).statusCode());
        assertEquals("RESET_TOKEN_INVALID", code(resetPassword(current, newPassword())));
    }

    @Test
    void publicRoutesKeepTheirLimitsPerClientAndPerAddress() throws Exception {
        var limits = new java.util.LinkedHashMap<String, Integer>();
        limits.put("/register", 3);
        limits.put("/verify-email", 10);
        limits.put("/resend-verification", 5);
        limits.put("/forgot-password", 5);
        limits.put("/reset-password", 10);
        for (var limit : limits.entrySet()) {
            for (int i = 1; i <= limit.getValue() + 1; i++) {
                var body = new HashMap<>(registration(newEmail()));
                body.put("token", newOpaqueCode());
                body.put("newPassword", NEW_PASSWORD);
                // A client cannot buy a new budget with a forged address.
                var answer = request(gateway, "POST", AUTH + limit.getKey(), null, body,
                        Map.of("X-Forwarded-For", "198.51.100." + i));
                assertEquals(i > limit.getValue(), answer.statusCode() == 429, limit.getKey() + " call " + i);
                if (i > limit.getValue()) {
                    assertEquals("RATE_LIMIT_EXCEEDED", code(answer));
                    assertTrue(answer.headers().firstValue("Retry-After").isPresent());
                }
            }
        }

        String known = newEmail();
        activeUser(known, PASSWORD);
        for (String email : List.of(known, newEmail())) {
            clearRateLimits();
            for (int i = 0; i < 4; i++) {
                assertEquals(i < 3 ? 202 : 429, request(gateway, "POST", AUTH + "/forgot-password", null,
                        registration(email)).statusCode());
            }
        }
        String pending = newEmail();
        jdbc.update("INSERT INTO users(email, full_name) VALUES (?, 'Pending')", pending);
        for (int i = 0; i < 4; i++) {
            assertEquals(202, resend(pending).statusCode(), "the spent budget of an address is visible");
        }
        awaitMail(pending, 3);
        Thread.sleep(300);
        assertEquals(3, SMTP.to(pending).size());
    }

    @Test
    void aMailOutageHidesNothingAndLeavesAUsableResend(CapturedOutput output) throws Exception {
        String email = newEmail();
        SMTP.down(true);
        assertEquals(201, register(gateway, email, Map.of()).statusCode());
        await(() -> SMTP.refused() == 3, "the sender did not use its three attempts");
        awaitLog(output, "Verification email delivery failed for user",
                "the lost message left no trace for the operator");
        assertEquals(1, openTokens(email, "EMAIL_VERIFICATION"));
        String active = newEmail();
        activeUser(active, PASSWORD);
        assertEquals(202, forgot(active).statusCode());
        assertEquals(202, forgot(newEmail()).statusCode());
        await(() -> SMTP.refused() == 6, "the reset sender did not use its three attempts");

        SMTP.down(false);
        assertEquals(202, resend(email).statusCode());
        assertEquals(200, verifyEmail(verificationToken(email, 1), newPassword()).statusCode());
        assertFalse(output.getAll().contains(email) || output.getAll().contains(active), "an address reached the logs");
    }

    @Test
    void passwordResetEndsEverySessionAndSendsOneNotice(CapturedOutput output) throws Exception {
        String email = newEmail();
        UUID user = activeUser(email, PASSWORD);
        var first = credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(email)));
        var second = credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(email)));
        jdbc.update("INSERT INTO personal_access_tokens(user_id, name, token_prefix, token_hash) VALUES (?, 'x', ?, ?)",
                user, "dfp_" + "a1".repeat(6), sha256(newOpaqueCode()));
        String token = resetToken(email, 1);
        String chosen = newPassword();
        var done = resetPassword(token, chosen);
        assertEquals(200, done.statusCode());
        assertTrue(JSON.readTree(done.body()).path("accessToken").isMissingNode());

        for (var old : List.of(first, second)) {
            assertEquals(401, request(gateway, "GET", AUTH + "/me", old.access(), null).statusCode());
            assertEquals(401, internalSession(old.access()).statusCode());
            assertEquals(401, request(gateway, "POST", AUTH + "/refresh", null,
                    Map.of("refreshToken", old.refresh())).statusCode());
        }
        assertEquals(0, count("SELECT count(*) FROM personal_access_tokens WHERE revoked_at IS NULL AND user_id = '"
                + user + "'"));
        assertEquals(401, request(gateway, "POST", AUTH + "/login", null, loginBody(email)).statusCode());
        credentials(request(gateway, "POST", AUTH + "/login", null, signIn(email, chosen)));
        assertOneNotice(email, 2);
        for (String secret : List.of(token, email, chosen)) {
            assertFalse(output.getAll().contains(secret), "a token, address or password appeared in logs");
        }
    }

    @Test
    void changingAPasswordSendsOneNotice() throws Exception {
        String email = newEmail();
        activeUser(email, PASSWORD);
        var session = credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(email)));
        assertEquals(403, request(gateway, "POST", AUTH + "/change-password", session.access(),
                Map.of("currentPassword", "Wrong1-password", "newPassword", newPassword())).statusCode());
        credentials(request(gateway, "POST", AUTH + "/change-password", session.access(),
                Map.of("currentPassword", PASSWORD, "newPassword", newPassword())));
        assertOneNotice(email, 1);
    }

    @Test
    void forgedIdentityIsRefusedAndABearerGivesNoIdentityOnPublicRoutes(CapturedOutput output) throws Exception {
        int users = count("SELECT count(*) FROM users");
        int tokens = count("SELECT count(*) FROM verification_tokens");
        for (String route : RECOVERY_ROUTES) {
            for (String header : List.of("X-DevFlow-Actor-Id", "X-Split-Client-Ip", "X-Split-Caller")) {
                assertEquals(403, request(gateway, "POST", AUTH + route, null, registration(newEmail()),
                        Map.of(header, UUID.randomUUID().toString())).statusCode(), route + " accepted " + header);
            }
            // Only the gateway may call the owner.
            assertEquals(403, request(owner, "POST", AUTH + route, null, registration(newEmail())).statusCode());
        }
        assertEquals(users, count("SELECT count(*) FROM users"));
        assertEquals(tokens, count("SELECT count(*) FROM verification_tokens"));

        String accessToken = "dfp_" + newOpaqueCode();
        String email = newEmail();
        var registered = request(gateway, "POST", AUTH + "/register", accessToken, registration(email));
        assertEquals(201, registered.statusCode());
        verificationToken(email, 1);
        assertEquals(401, request(gateway, "GET", AUTH + "/me", accessToken, null).statusCode());
        assertFalse(output.getAll().contains(accessToken), "a personal access token appeared in logs");
    }

    @Test
    void aVerifiedRegistrationIsNotLinkedByItsEmail() throws Exception {
        long identity = 9083430;
        String email = "github-" + identity + "@example.test";
        assertEquals(201, register(gateway, email, Map.of()).statusCode());
        assertEquals(200, verifyEmail(verificationToken(email, 1), newPassword()).statusCode());
        int users = count("SELECT count(*) FROM users");
        int sessions = count("SELECT count(*) FROM auth_session_families");
        var web = request(gateway, "POST", AUTH + "/oauth/github/authorize", null, null);
        String binding = cookie(web, "devflow_oauth_binding", "SameSite=Lax", "/api/v1/auth/oauth/github");
        var mobile = callback(mobileStart("LOGIN", newVerifier(), null), identity, Map.of());
        assertEquals("GITHUB_ACCOUNT_LINK_REQUIRED", field(URI.create(location(mobile)).getRawQuery(), "error"));
        assertEquals("GITHUB_ACCOUNT_LINK_REQUIRED", field(URI.create(location(
                callback(web, identity, Map.of("Cookie", binding)))).getRawQuery(), "error"));
        assertEquals(users, count("SELECT count(*) FROM users"));
        assertEquals(sessions, count("SELECT count(*) FROM auth_session_families"));
        assertEquals(0, count("SELECT count(*) FROM user_identities WHERE provider_user_id = '9083430'"));
    }

    @Test
    void cleanupRemovesOnlyExpiredRowsAndRunsOnlyInAuth() throws Exception {
        UUID user = activeUser(newEmail(), PASSWORD);
        String abandoned = newEmail();
        String recent = newEmail();
        jdbc.update("INSERT INTO users(email, full_name, created_at) VALUES (?, 'x', now() - interval '8 days'),"
                + " (?, 'x', now() - interval '6 days')", abandoned, recent);
        jdbc.update("UPDATE users SET created_at = now() - interval '90 days' WHERE id = ?", user);
        var gone = List.of(storeToken(user, "EMAIL_VERIFICATION", "-8 days", null),
                storeToken(user, "PASSWORD_RESET", "1 day", "now() - interval '8 days'"),
                storeToken(user, "OAUTH_HANDOFF", "-8 days", null));
        var kept = List.of(storeToken(user, "EMAIL_VERIFICATION", "-6 days", null),
                storeToken(user, "PASSWORD_RESET", "10 minutes", null));
        for (String expiry : List.of("-8 days", "6 days")) {
            jdbc.update("INSERT INTO workspace_invitations(workspace_id, email, token_hash, expires_at)"
                    + " VALUES (?, ?, ?, now() + ?::interval)", workspace, "cleanup-" + newEmail(), sha256(newOpaqueCode()), expiry);
            jdbc.update("INSERT INTO oauth_flows(state_hash, binding_hash, intent, code_verifier, expires_at)"
                            + " VALUES (?, ?, 'LOGIN', ?, now() + ?::interval)",
                    sha256(newOpaqueCode()), sha256("cleanup"), newOpaqueCode(), expiry);
        }
        for (String age : List.of("31 days", "1 day")) {
            jdbc.update("INSERT INTO personal_access_tokens(user_id, name, token_prefix, token_hash, revoked_at)"
                            + " VALUES (?, 'cleanup', ?, ?, now() - ?::interval)",
                    user, "dfp_" + sha256(newOpaqueCode()).substring(0, 12), sha256(newOpaqueCode()), age);
        }

        owner.getBean(VerificationCleanupJob.class).purge();

        assertEquals(1, count("SELECT count(*) FROM users WHERE id = '" + user + "'"));
        assertEquals(0, count("SELECT count(*) FROM users WHERE email = '" + abandoned + "'"));
        assertEquals(1, count("SELECT count(*) FROM users WHERE email = '" + recent + "'"));
        for (String token : gone) assertEquals(0, tokenRows(token));
        for (String token : kept) assertEquals(1, tokenRows(token));
        assertEquals(1, count("SELECT count(*) FROM workspace_invitations WHERE email LIKE 'cleanup-%'"));
        assertEquals(1, count("SELECT count(*) FROM personal_access_tokens WHERE name = 'cleanup'"));
        assertEquals(1, count("SELECT count(*) FROM oauth_flows WHERE binding_hash = '" + sha256("cleanup") + "'"));

        var jobs = owner.getBeansOfType(org.springframework.scheduling.config.ScheduledTaskHolder.class).values()
                .stream().flatMap(holder -> holder.getScheduledTasks().stream()).map(Object::toString).toList();
        assertEquals(1, jobs.stream().filter(job -> job.contains("VerificationCleanupJob.purge")).count(),
                "scheduled jobs: " + jobs);
        assertTrue(gateway.getBeansOfType(VerificationCleanupJob.class).isEmpty());
        assertTrue(gateway.getBeansOfType(org.springframework.scheduling.config.ScheduledTaskHolder.class).isEmpty());
    }

    @Test
    void withoutAMailHostAuthStartsAndAnswersLikeTheMonolith(CapturedOutput output) throws Exception {
        var args = java.util.Arrays.stream(authArguments).filter(arg -> !arg.startsWith("--devflow.auth.mail."))
                .toArray(String[]::new);
        String email = newEmail();
        try (var silent = start("auth", args)) {
            assertFalse(silent.containsBean("authMailSender"));
            for (String route : List.of("/register", "/resend-verification", "/forgot-password")) {
                var body = registration(email);
                assertEquals("/register".equals(route) ? 201 : 202, request(silent, "POST", AUTH + route, null, body,
                        signed("gateway", "POST", AUTH + route, null, body, Instant.now().plusSeconds(9)))
                        .statusCode());
            }
            awaitLog(output, "No mail sender configured", "the missing mail host is not logged");
        }
        assertEquals(1, openTokens(email, "EMAIL_VERIFICATION"));
        assertTrue(SMTP.to(email).isEmpty());
        assertFalse(output.getAll().contains(email), "an address reached the logs");
    }

    // --- Workspaces and invitations (slice W3.2) ---

    @Test
    void creatingAWorkspaceNeedsASessionAndKeepsTheOwnershipQuota() throws Exception {
        var owner = person();
        assertEquals(401, request(gateway, "POST", AUTH + "/workspaces", null, Map.of("name", "None")).statusCode());
        var invalid = request(gateway, "POST", AUTH + "/workspaces", owner.access(), Map.of("name", "   "));
        assertEquals(400, invalid.statusCode());
        assertEquals(0, owned(owner));

        var first = createWorkspace(owner, "  Split   Team ");
        var second = createWorkspace(owner, "Split Team");
        assertEquals("Split Team", first.path("name").asText());
        assertEquals("OWNER", first.path("role").asText());
        assertTrue(first.path("slug").asText().startsWith("split-team"));
        assertNotEquals(first.path("slug").asText(), second.path("slug").asText());
        assertEquals(2, JSON.readTree(request(gateway, "GET", AUTH + "/workspaces", owner.access(), null).body()).size());
        assertEquals(200, access("board", first.path("id").asText(), owner).statusCode());

        jdbc.update("""
                INSERT INTO workspaces(name, slug, owner_id)
                SELECT 'Quota', 'quota-' || gen_random_uuid(), ? FROM generate_series(1, 7)
                """, owner.id());
        var start = new java.util.concurrent.CountDownLatch(1);
        var creates = new ArrayList<CompletableFuture<Integer>>();
        for (int i = 0; i < 2; i++) {
            creates.add(CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                    return request(gateway, "POST", AUTH + "/workspaces", owner.access(), Map.of("name", "Last"))
                            .statusCode();
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            }));
        }
        start.countDown();
        assertEquals(List.of(201, 409), creates.stream().map(CompletableFuture::join).sorted().toList());
        assertEquals(10, owned(owner));
        var full = request(gateway, "POST", AUTH + "/workspaces", owner.access(), Map.of("name", "Eleventh"));
        assertEquals("WORKSPACE_LIMIT_REACHED", code(full));
        var limited = request(gateway, "POST", AUTH + "/workspaces", owner.access(), Map.of("name", "Twelfth"));
        assertEquals(429, limited.statusCode());
        assertEquals("RATE_LIMIT_EXCEEDED", code(limited));
        assertEquals(10, owned(owner));
    }

    @Test
    void anInvitedAccountCanUseTheWorkspaceInEveryServiceOnTheNextRequest(CapturedOutput output) throws Exception {
        var owner = person();
        var guest = person();
        String space = createWorkspace(owner, "Shared Team").path("id").asText();
        for (String caller : List.of("board", "gitci", "notification")) {
            assertEquals(403, access(caller, space, guest).statusCode(), caller);
        }
        var invited = invite(owner, space, guest.email().toUpperCase(Locale.ROOT), "ADMIN");
        assertEquals(201, invited.statusCode());
        String invitation = JSON.readTree(invited.body()).path("id").asText();
        String token = invitationToken(guest.email(), 1);
        assertTrue(SMTP.to(guest.email()).getFirst().text()
                .contains("https://split.example.test/invitations/accept?token="));
        assertEquals(0, OPEN_TRANSACTIONS.get(), "the invitation was sent inside a database transaction");
        assertEquals(sha256(token), jdbc.queryForObject("SELECT token_hash FROM workspace_invitations WHERE id = ?",
                String.class, UUID.fromString(invitation)));
        assertFalse(invited.body().contains(token), "the response reveals the invitation token");
        var listed = request(gateway, "GET", invitations(space), owner.access(), null);
        assertEquals(200, listed.statusCode());
        assertEquals(1, JSON.readTree(listed.body()).size());

        // Reading the preview or accepting while signed out changes nothing.
        assertEquals(200, preview(token).statusCode());
        assertEquals(401, accept(null, token).statusCode());
        assertEquals(403, access("board", space, guest).statusCode());

        var accepted = accept(guest, token);
        assertEquals(200, accepted.statusCode());
        assertEquals("ADMIN", JSON.readTree(accepted.body()).path("role").asText());
        for (String caller : List.of("board", "gitci", "notification")) {
            var decision = access(caller, space, guest);
            assertEquals(200, decision.statusCode(), caller);
            assertEquals("ADMIN", JSON.readTree(decision.body()).path("role").asText(), caller);
        }
        assertEquals(200, request(gateway, "GET", invitations(space), guest.access(), null).statusCode());
        refused(accept(guest, token), 400, "INVITATION_INVALID");
        refused(preview(token), 400, "INVITATION_INVALID");
        assertEquals(List.of("WORKSPACE_INVITATION_ACCEPTED", "WORKSPACE_INVITATION_CREATED"), audit(space));
        for (String secret : List.of(token, owner.email(), guest.email())) {
            assertFalse(output.getAll().contains(secret), "a token or address appeared in logs");
        }
    }

    @Test
    void theInvitationPreviewIsPublicAndRevealsNoAccount() throws Exception {
        var owner = person();
        var known = person();
        String unknown = newEmail();
        String space = createWorkspace(owner, "Preview Team").path("id").asText();
        for (String email : List.of(known.email(), unknown)) {
            var invited = JSON.readTree(invite(owner, space, email, null).body());
            assertEquals("MEMBER", invited.path("role").asText());
            var shown = preview(invitationToken(email, 1));
            assertEquals(200, shown.statusCode());
            assertEquals("no-store", shown.headers().firstValue("Cache-Control").orElse(""));
            var fields = new java.util.TreeSet<String>();
            JSON.readTree(shown.body()).fieldNames().forEachRemaining(fields::add);
            assertEquals(java.util.Set.of("workspaceName", "role", "inviterName", "expiresAt"), fields);
            for (String hidden : List.of(email, owner.email(), space, owner.id().toString())) {
                assertFalse(shown.body().contains(hidden), "the preview reveals more than the invitation");
            }
        }
        assertEquals(400, request(gateway, "GET", AUTH + "/invitations/preview", null, null).statusCode());
        String path = AUTH + "/invitations/preview?token=" + newOpaqueCode();
        assertEquals(403, request(AuthSplitHttpIntegrationTest.owner, "GET", path, null, null).statusCode(), "Auth accepted an unsigned call");
        assertEquals(403, request(gateway, "GET", path, null, null,
                Map.of("X-DevFlow-Actor-Id", owner.id().toString())).statusCode());

        clearRateLimits();
        for (int i = 0; i < 20; i++) {
            refused(request(gateway, "GET", path, null, null), 400, "INVITATION_INVALID");
        }
        assertEquals(429, request(gateway, "GET", path, null, null).statusCode());
    }

    @Test
    void anInvitationForAnotherEmailOrARevokedOrExpiredOneAddsNobody() throws Exception {
        var owner = person();
        var guest = person();
        var stranger = person();
        String space = createWorkspace(owner, "Closed Team").path("id").asText();
        String first = JSON.readTree(invite(owner, space, guest.email(), "MEMBER").body()).path("id").asText();
        String token = invitationToken(guest.email(), 1);

        refused(accept(stranger, token), 403, "INVITATION_EMAIL_MISMATCH");
        refused(accept(guest, newOpaqueCode()), 400, "INVITATION_INVALID");
        assertEquals(200, preview(token).statusCode());

        jdbc.update("UPDATE workspace_invitations SET expires_at = now() - interval '1 minute' WHERE id = ?",
                UUID.fromString(first));
        refused(accept(guest, token), 410, "INVITATION_EXPIRED");
        refused(preview(token), 410, "INVITATION_EXPIRED");

        // An expired invitation does not block a new one. A revoked one cannot be used.
        String second = JSON.readTree(invite(owner, space, guest.email(), "MEMBER").body()).path("id").asText();
        String renewed = invitationToken(guest.email(), 2);
        assertEquals(204, revoke(owner, space, second).statusCode());
        refused(accept(guest, renewed), 400, "INVITATION_INVALID");
        refused(preview(renewed), 400, "INVITATION_INVALID");
        refused(revoke(owner, space, second), 404, "INVITATION_NOT_FOUND");
        assertEquals(1, members(space));
        assertEquals(List.of("WORKSPACE_INVITATION_CREATED", "WORKSPACE_INVITATION_CREATED",
                "WORKSPACE_INVITATION_REVOKED"), audit(space));
    }

    @Test
    void twoAcceptsOfOneInvitationAddOneMember() throws Exception {
        var owner = person();
        var guest = person();
        String space = createWorkspace(owner, "Race Team").path("id").asText();
        invite(owner, space, guest.email(), "MEMBER");
        String token = invitationToken(guest.email(), 1);
        var body = Map.of("token", token);
        var requests = new ArrayList<CompletableFuture<HttpResponse<String>>>();
        for (int i = 0; i < 2; i++) {
            requests.add(HTTP.sendAsync(httpRequest(gateway, "POST", AUTH + "/invitations/accept", guest.access(),
                    body, Map.of()), HttpResponse.BodyHandlers.ofString()));
        }
        var statuses = requests.stream().map(CompletableFuture::join).map(HttpResponse::statusCode).sorted().toList();
        assertEquals(List.of(200, 400), statuses);
        assertEquals(2, members(space));
        assertEquals(List.of("WORKSPACE_INVITATION_ACCEPTED", "WORKSPACE_INVITATION_CREATED"), audit(space));
    }

    @Test
    void acceptingAsAMemberKeepsTheRoleAndARacingRevokeHasOneWinner() throws Exception {
        var owner = person();
        var guest = person();
        String space = createWorkspace(owner, "Kept Role Team").path("id").asText();
        join(space, guest, "ADMIN");
        invite(owner, space, guest.email(), "MEMBER");
        var accepted = accept(guest, invitationToken(guest.email(), 1));
        assertEquals(200, accepted.statusCode());
        assertEquals("ADMIN", JSON.readTree(accepted.body()).path("role").asText());
        assertEquals("ADMIN", JSON.readTree(access("board", space, guest).body()).path("role").asText());
        assertEquals(2, members(space));

        String raced = createWorkspace(owner, "Raced Team").path("id").asText();
        String invitation = JSON.readTree(invite(owner, raced, guest.email(), "MEMBER").body()).path("id").asText();
        var body = Map.of("token", invitationToken(guest.email(), 2));
        var accept = HTTP.sendAsync(httpRequest(gateway, "POST", AUTH + "/invitations/accept", guest.access(), body,
                Map.of()), HttpResponse.BodyHandlers.ofString());
        var revoke = HTTP.sendAsync(httpRequest(gateway, "DELETE", invitations(raced) + "/" + invitation,
                owner.access(), null, Map.of()), HttpResponse.BodyHandlers.ofString());
        boolean joined = accept.join().statusCode() == 200;
        assertEquals(joined ? 404 : 204, revoke.join().statusCode());
        assertEquals(joined ? 200 : 400, accept.join().statusCode());
        assertEquals(joined ? 2 : 1, members(raced));
    }

    @Test
    void onlyManagersReachInvitationsAndNobodyInvitesAboveTheirOwnRole() throws Exception {
        var owner = person();
        var admin = person();
        var member = person();
        var outsider = person();
        String space = createWorkspace(owner, "Managed Team").path("id").asText();
        String foreign = createWorkspace(outsider, "Foreign Team").path("id").asText();
        join(space, admin, "ADMIN");
        join(space, member, "MEMBER");
        String open = JSON.readTree(invite(owner, space, newEmail(), "MEMBER").body()).path("id").asText();
        int rows = count("SELECT count(*) FROM workspace_invitations");

        for (String target : List.of(space, UUID.randomUUID().toString())) {
            var answers = new ArrayList<JsonNode>();
            for (var caller : target.equals(space) ? List.of(member, outsider) : List.of(outsider)) {
                for (var answer : List.of(invite(caller, target, newEmail(), "MEMBER"), revoke(caller, target, open),
                        request(gateway, "GET", invitations(target), caller.access(), null))) {
                    refused(answer, 403, "WORKSPACE_PERMISSION_DENIED");
                    answers.add(JSON.readTree(answer.body()).path("detail"));
                }
            }
            assertEquals(1, new java.util.HashSet<>(answers).size(), "the answer tells whether the workspace exists");
        }
        refused(invite(admin, space, newEmail(), "ADMIN"), 403, "WORKSPACE_PERMISSION_DENIED");
        refused(invite(owner, space, newEmail(), "OWNER"), 400, "VALIDATION_FAILED");
        refused(revoke(outsider, foreign, open), 404, "INVITATION_NOT_FOUND");
        assertEquals(rows, count("SELECT count(*) FROM workspace_invitations"));
        assertEquals(1, count("SELECT count(*) FROM workspace_invitations WHERE status = 'PENDING' AND id = '"
                + open + "'"));

        assertEquals(201, invite(admin, space, newEmail(), "MEMBER").statusCode());
        assertEquals(204, revoke(admin, space, open).statusCode());
    }

    @Test
    void invitationLimitsHoldPerWorkspaceAndPerUser() throws Exception {
        var owner = person();
        var guest = person();
        String space = createWorkspace(owner, "Limited Team").path("id").asText();
        assertEquals(201, invite(owner, space, guest.email(), "MEMBER").statusCode());
        refused(invite(owner, space, guest.email(), "MEMBER"), 409, "INVITATION_ALREADY_PENDING");
        jdbc.update("""
                INSERT INTO workspace_invitations(workspace_id, email, token_hash, expires_at)
                SELECT ?, 'pending-' || n || '@example.test', encode(sha256((?::text || n)::bytea), 'hex'),
                       now() + interval '1 day' FROM generate_series(1, 99) n
                """, UUID.fromString(space), space);
        for (int i = 3; i <= 20; i++) {
            refused(invite(owner, space, newEmail(), "MEMBER"), 409, "INVITATION_LIMIT_REACHED");
        }
        refused(invite(owner, space, newEmail(), "MEMBER"), 429, "RATE_LIMIT_EXCEEDED");
        assertEquals(100, count("SELECT count(*) FROM workspace_invitations WHERE workspace_id = '" + space + "'"));

        for (int i = 0; i < 10; i++) {
            refused(accept(guest, newOpaqueCode()), 400, "INVITATION_INVALID");
        }
        refused(accept(guest, invitationToken(guest.email(), 1)), 429, "RATE_LIMIT_EXCEEDED");
        assertEquals(1, members(space));
    }

    @Test
    void settingsCheckTheDefaultBoardWithBoardOutsideATransaction() throws Exception {
        var owner = person();
        var member = person();
        String space = createWorkspace(owner, "Settings Team").path("id").asText();
        join(space, member, "MEMBER");
        UUID board = UUID.randomUUID();
        UUID foreignBoard = UUID.randomUUID();
        BOARDS.put(board, UUID.fromString(space));
        BOARDS.put(foreignBoard, workspace);

        String unknownSpace = UUID.randomUUID().toString();
        for (String target : List.of(space, unknownSpace)) {
            refused(patchSettings(member, target, Map.of("name", "Taken", "defaultBoardId", board.toString())),
                    403, "WORKSPACE_PERMISSION_DENIED");
        }
        assertEquals(401, request(gateway, "PATCH", "/api/v1/workspaces/" + space, null, Map.of("name", "X")).statusCode());
        assertEquals(400, patchSettings(owner, space, Map.of("name", " ", "defaultBoardId", board.toString()))
                .statusCode());
        assertEquals(400, patchSettings(owner, space, Map.of("ownerId", member.id().toString())).statusCode());
        assertEquals(List.of(), BOARD_READS, "a refused update reached Board");

        for (UUID wrong : List.of(foreignBoard, UUID.randomUUID())) {
            assertEquals(400, patchSettings(owner, space, Map.of("name", "Half", "defaultBoardId", wrong.toString()))
                    .statusCode());
        }
        assertEquals("Settings Team", settings(owner, space).path("name").asText());
        assertEquals(List.of(), audit(space));

        var saved = patchSettings(owner, space, Map.of("name", " Renamed  Team ", "defaultBoardId", board.toString()));
        assertEquals(200, saved.statusCode());
        assertEquals("Renamed Team", JSON.readTree(saved.body()).path("name").asText());
        assertEquals(board.toString(), JSON.readTree(saved.body()).path("defaultBoardId").asText());
        assertEquals(board.toString(), settings(owner, space).path("defaultBoardId").asText());
        assertEquals("defaultBoardId,name", jdbc.queryForObject(
                "SELECT changed_fields FROM workspace_security_audit_events WHERE workspace_id = ?", String.class,
                UUID.fromString(space)));
        // The same update again changes nothing and leaves no second audit row.
        assertEquals(200, patchSettings(owner, space, Map.of("name", "Renamed Team", "defaultBoardId", board.toString()))
                .statusCode());
        assertEquals(List.of("WORKSPACE_SETTINGS_UPDATED"), audit(space));

        // A board that was archived or deleted since is no longer shown.
        BOARDS.remove(board);
        assertTrue(settings(owner, space).path("defaultBoardId").isNull());
        assertTrue(BOARD_READS.stream().allMatch("auth default-board"::equals), "Auth used another Board read");
        assertEquals(0, OPEN_TRANSACTIONS.get(), "Board was called inside a database transaction");
    }

    private static double unansweredBoardReads() {
        return owner.getBean(io.micrometer.core.instrument.MeterRegistry.class)
                .counter("devflow.auth.default_board.unavailable").count();
    }

    @Test
    void aBoardOutageHidesTheDefaultBoardAndNothingElse() throws Exception {
        var owner = person();
        var guest = person();
        String space = createWorkspace(owner, "Outage Team").path("id").asText();
        UUID board = UUID.randomUUID();
        BOARDS.put(board, UUID.fromString(space));
        assertEquals(200, patchSettings(owner, space, Map.of("defaultBoardId", board.toString())).statusCode());

        for (var outage : List.of(BoardState.FAILING, BoardState.HANGING)) {
            BOARD_STATE.set(outage);
            double before = unansweredBoardReads();
            assertTrue(settings(owner, space).path("defaultBoardId").isNull(), outage.name());
            assertEquals(before + 1, unansweredBoardReads(), "an outage must be counted");
            var unsaved = patchSettings(owner, space, Map.of("name", "Half", "defaultBoardId", board.toString()));
            refused(unsaved, 503, "BOARD_UNAVAILABLE");
            var stored = jdbc.queryForMap("SELECT name, default_board_id FROM workspaces WHERE id = ?",
                    UUID.fromString(space));
            assertNotEquals("Half", stored.get("name"));
            assertEquals(board, stored.get("default_board_id"));
            var renamed = patchSettings(owner, space, Map.of("name", "Team " + outage));
            assertEquals(200, renamed.statusCode());
            assertEquals("Team " + outage, JSON.readTree(renamed.body()).path("name").asText());
        }

        // The default board stays stored, so a route that checks it would be seen here.
        BOARD_READS.clear();
        clearRateLimits();
        var session = credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(owner.email())));
        assertEquals(200, request(gateway, "POST", AUTH + "/refresh", null,
                Map.of("refreshToken", session.refresh())).statusCode());
        for (String path : List.of("/me", "/workspaces", "/workspaces/" + space + "/members",
                "/workspaces/" + space + "/invitations")) {
            assertEquals(200, request(gateway, "GET", AUTH + path, owner.access(), null).statusCode(), path);
        }
        invite(owner, space, guest.email(), "MEMBER");
        String token = invitationToken(guest.email(), 1);
        assertEquals(200, preview(token).statusCode());
        assertEquals(200, accept(guest, token).statusCode());
        createWorkspace(guest, "During the outage");
        assertEquals(List.of(), BOARD_READS, "a route other than workspace settings called Board");
        var clear = new HashMap<String, String>();
        clear.put("defaultBoardId", null);
        assertEquals(200, patchSettings(owner, space, clear).statusCode());
        assertEquals(List.of(), BOARD_READS, "removing the default board needs no answer from Board");
    }

    @Test
    void theAuditLogMergesBothSourcesAndPagesWithOneCutoff() throws Exception {
        pauseErasure();
        var admin = person();
        String space = createWorkspace(admin, "Audit Merge").path("id").asText();
        Instant start = Instant.parse("2026-12-01T08:00:00.000001Z");
        var expected = new ArrayList<String>();
        // Three rows per microsecond, two of them from Board: Auth first, then Board by unsigned identifier.
        for (int i = 39; i >= 0; i--) {
            Instant at = start.plus(i, java.time.temporal.ChronoUnit.MICROS);
            UUID high = UUID.fromString("%08x-0000-4000-8000-000000000001".formatted(0xf0000000L + i));
            UUID low = UUID.fromString("%08x-0000-4000-8000-000000000001".formatted(0x10000000L + i));
            expected.add("AUTH:" + authAudit(space, UUID.randomUUID(), admin.id(), "WORKSPACE_SETTINGS_UPDATED", at));
            boardAudit(space, low, admin.id(), "TASK_CREATED", at);
            boardAudit(space, high, null, "TASK_MOVED", at);
            expected.add("BOARD:" + high);
            expected.add("BOARD:" + low);
        }
        boardAudit(UUID.randomUUID().toString(), UUID.randomUUID(), admin.id(), "TASK_CREATED", start);

        var first = auditLog(admin, space, "");
        var seen = new ArrayList<>(auditIds(first));
        String cutoff = JSON.readTree(first.body()).path("cutoff").asText();
        // Newer than the cutoff, so later pages must not shift.
        authAudit(space, UUID.randomUUID(), admin.id(), "WORKSPACE_SETTINGS_UPDATED", Instant.now().plusSeconds(3));
        boardAudit(space, UUID.randomUUID(), admin.id(), "TASK_CREATED", Instant.now().plusSeconds(3));
        seen.addAll(auditIds(auditLog(admin, space, "&page=1&cutoff=" + cutoff)));
        var last = auditLog(admin, space, "&page=2&cutoff=" + cutoff);
        seen.addAll(auditIds(last));
        assertEquals(expected, seen);
        assertFalse(JSON.readTree(last.body()).path("hasNext").asBoolean(true));

        var row = JSON.readTree(first.body()).path("items").get(1);
        assertEquals("SYSTEM_GIT", row.path("actorKind").asText());
        assertTrue(row.path("actorId").isNull());
        assertEquals("title", row.path("changedFields").get(0).asText());
        assertEquals(40, auditIds(auditLog(admin, space, "&source=AUTH&cutoff=" + cutoff)).size());
        assertEquals(40, auditIds(auditLog(admin, space, "&action=TASK_MOVED&cutoff=" + cutoff)).size());
        assertEquals(2, auditIds(auditLog(admin, space, "&actor=" + admin.id() + "&from=" + start + "&to=" + start)).size());
        // Bounds outside the range the private read can carry must not turn into an error or a wrong page.
        assertEquals(expected.subList(0, 50), auditIds(auditLog(admin, space,
                "&from=0001-01-01T00:00:00Z&to=9999-12-31T23:59:59.999999999Z&cutoff=" + cutoff)));
        assertEquals(List.of(), auditIds(auditLog(admin, space, "&source=BOARD&cutoff=1960-01-01T00:00:00Z")));

        assertTrue(BOARD_READS.stream().allMatch("auth audit-slice"::equals), "Auth used another Board read");
        assertEquals(0, OPEN_TRANSACTIONS.get(), "Board was called inside a database transaction");
        assertEquals(0, HELD_CONNECTIONS.get(), "Auth kept a database connection while Board answered");

        for (String format : List.of("csv", "json")) {
            var export = auditExport(admin, space, "&format=" + format + "&cutoff=" + cutoff);
            assertEquals(200, export.statusCode());
            assertTrue(export.headers().firstValue("Content-Disposition").orElse("").contains("workspace-audit." + format));
            assertEquals("no-store", export.headers().firstValue("Cache-Control").orElse(""));
            assertEquals(List.of("nosniff"), export.headers().allValues("X-Content-Type-Options"));
            var ids = "json".equals(format) ? JSON.readTree(export.body()).findValuesAsText("id")
                    : export.body().lines().skip(1).map(line -> line.split(",")[0].replace("\"", "")).toList();
            assertEquals(expected, ids, format);
        }
        assertEquals(0, HELD_CONNECTIONS.get(), "an export kept a database connection while Board answered");
    }

    @Test
    void theAuditLogRefusesEverybodyButAdminsBeforeBoardIsAsked() throws Exception {
        var admin = person();
        var member = person();
        var outsider = person();
        String space = createWorkspace(admin, "Audit Access").path("id").asText();
        join(space, member, "MEMBER");
        boardAudit(space, UUID.randomUUID(), admin.id(), "TASK_CREATED", Instant.now().minusSeconds(60));
        for (var denied : List.of(member, outsider)) {
            refused(auditLog(denied, space, ""), 403, "WORKSPACE_PERMISSION_DENIED");
            refused(auditExport(denied, space, "&format=csv"), 403, "WORKSPACE_PERMISSION_DENIED");
        }
        refused(auditLog(admin, UUID.randomUUID().toString(), ""), 403, "WORKSPACE_PERMISSION_DENIED");
        for (String path : List.of("/api/v1/audit-logs", "/api/v1/audit-logs/export")) {
            assertEquals(401, request(gateway, "GET", path + "?workspaceId=" + space + "&format=csv", null, null).statusCode());
            assertEquals(401, request(gateway, "GET", path + "?workspaceId=" + space + "&format=csv", "forged", null)
                    .statusCode());
            assertEquals(403, request(owner, "GET", path + "?workspaceId=" + space + "&format=csv", admin.access(), null)
                    .statusCode(), "a call without the gateway's signature");
        }
        refused(auditLog(admin, space, "&source=GITCI"), 400, "INVALID_AUDIT_FILTER");
        refused(auditLog(admin, space, "&page=200"), 400, "INVALID_AUDIT_FILTER");
        refused(auditExport(admin, space, "&format=xml"), 400, "INVALID_EXPORT_FORMAT");
        assertEquals(List.of(), BOARD_READS, "a refused request reached Board");

        jdbc.update("UPDATE workspace_members SET role = 'ADMIN' WHERE user_id = ?", member.id());
        assertEquals(200, auditLog(member, space, "").statusCode());
    }

    @Test
    void anUnusableBoardAnswerIsNeverAPartialAuditLog() throws Exception {
        var admin = person();
        String space = createWorkspace(admin, "Audit Outage").path("id").asText();
        Instant at = Instant.now().minusSeconds(600);
        String own = "AUTH:" + authAudit(space, UUID.randomUUID(), admin.id(), "WORKSPACE_SETTINGS_UPDATED", at);
        for (int i = 0; i < 510; i++) boardAudit(space, UUID.randomUUID(), admin.id(), "TASK_CREATED", at.minusSeconds(i));
        byte[] otherKey = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
        var pages = new AtomicInteger();
        var outages = new java.util.LinkedHashMap<String, Runnable>();
        outages.put("stopped", () -> BOARD_STATE.set(BoardState.FAILING));
        outages.put("hanging", () -> BOARD_STATE.set(BoardState.HANGING));
        outages.put("fails on the second page", () -> ON_AUDIT_READ.set(() -> {
            if (pages.incrementAndGet() % 2 == 0) throw new IllegalStateException("Board went away");
        }));
        outages.put("badly signed", () -> badAnswer("{\"items\":[],\"hasMore\":false}", otherKey));
        outages.put("no JSON", () -> badAnswer("true", gatewayKey));
        outages.put("without rows", () -> badAnswer("{\"hasMore\":false}", gatewayKey));
        String older = auditRow(new UUID(-1, 1), "2026-12-20T10:00:00Z");
        String newer = auditRow(new UUID(-1, 2), "2026-12-20T10:00:00Z");
        outages.put("a repeated row", () -> badAnswer("{\"items\":[" + newer + "," + newer + "],\"hasMore\":false}", gatewayKey));
        outages.put("rows in the wrong order",
                () -> badAnswer("{\"items\":[" + older + "," + newer + "],\"hasMore\":false}", gatewayKey));
        outages.put("a second page that repeats the first", () -> badAnswer("{\"items\":[" + newer + "],\"hasMore\":true}", gatewayKey));
        outages.put("more to come, but no rows", () -> badAnswer("{\"items\":[],\"hasMore\":true}", gatewayKey));
        try {
            for (var outage : outages.entrySet()) {
                BOARD_STATE.set(BoardState.UP);
                ON_AUDIT_READ.set(() -> {});
                outage.getValue().run();
                double before = unansweredAuditReads();
                long started = System.nanoTime();
                var list = auditLog(admin, space, "&page=10");
                assertTrue(Duration.ofNanos(System.nanoTime() - started).toMillis() < 2_500, outage.getKey());
                var export = auditExport(admin, space, "&format=csv");
                for (var answer : List.of(list, export)) {
                    refused(answer, 503, "AUDIT_SOURCE_UNAVAILABLE");
                    assertFalse(answer.body().contains(space), "a refusal carried rows");
                    assertTrue(answer.headers().firstValue("Content-Disposition").isEmpty(), outage.getKey());
                }
                assertEquals(before + 2, unansweredAuditReads(), "an outage must be counted: " + outage.getKey());
                // The workspace administration rows need nothing from Board.
                BOARD_READS.clear();
                assertEquals(List.of(own), auditIds(auditLog(admin, space, "&source=AUTH")), outage.getKey());
                assertEquals(1, auditIds(auditLog(admin, space, "&action=WORKSPACE_SETTINGS_UPDATED")).size());
                assertEquals(200, auditExport(admin, space, "&format=csv&source=AUTH").statusCode());
                assertEquals(List.of(), BOARD_READS, "the administration filter called Board");
            }
        } finally {
            boardOwner.removeContext("/reads/");
            ScopedReads.registerHandler(boardOwner, "board", gatewayKey, AuthSplitHttpIntegrationTest::boardRead);
        }
        BOARD_STATE.set(BoardState.UP);
        // Each failed export gave its slot back.
        assertEquals(200, auditExport(admin, space, "&format=json").statusCode());
    }

    private static String auditRow(UUID id, String time) {
        return """
                {"localId":"%s","action":"TASK_MOVED","resourceType":"TASK","actorKind":"SYSTEM_GIT","changedFields":[],
                "occurredAt":"%s"}""".formatted(id, time);
    }

    private static void badAnswer(String body, byte[] key) {
        boardOwner.removeContext("/reads/");
        boardOwner.createContext("/reads/", exchange -> {
            try (exchange) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("X-Result", SplitRuntimeEndpoints.hmac(key,
                        exchange.getRequestHeaders().getFirst("X-Read") + body));
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
    }

    @Test
    void anAdminDemotedWhileBoardAnswersGetsNoExport() throws Exception {
        var founder = person();
        var admin = person();
        String space = createWorkspace(founder, "Audit Demotion").path("id").asText();
        join(space, admin, "ADMIN");
        boardAudit(space, UUID.randomUUID(), founder.id(), "TASK_CREATED", Instant.now().minusSeconds(60));
        ON_AUDIT_READ.set(() -> jdbc.update("UPDATE workspace_members SET role = 'MEMBER' WHERE user_id = ?", admin.id()));
        var export = auditExport(admin, space, "&format=csv");
        refused(export, 403, "WORKSPACE_PERMISSION_DENIED");
        assertTrue(export.headers().firstValue("Content-Disposition").isEmpty());
        assertEquals(List.of("auth audit-slice"), BOARD_READS);
    }

    @Test
    void theLastPageAndTheLargestExportFitTheirBudgets() throws Exception {
        var admin = person();
        String space = createWorkspace(admin, "Audit Volume").path("id").asText();
        Instant at = Instant.parse("2026-12-02T08:00:00Z");
        var rows = new ArrayList<BoardAuditRow>();
        for (int i = 0; i < 10_000; i++) rows.add(new BoardAuditRow(UUID.randomUUID(), "TASK_CREATED", admin.id(), at.plusMillis(i)));
        BOARD_AUDIT.put(UUID.fromString(space), rows);

        assertEquals(50, auditIds(auditLog(admin, space, "&page=199")).size());
        assertEquals(20, BOARD_READS.size());
        var slow = new AtomicInteger();
        // Slower than the two seconds of other reads, but within the budget of an export.
        ON_AUDIT_READ.set(() -> {
            if (slow.getAndIncrement() < 5) pause(500);
        });
        var export = auditExport(admin, space, "&format=csv");
        assertEquals(200, export.statusCode());
        assertEquals(10_001, export.body().lines().count());

        ON_AUDIT_READ.set(() -> {});
        rows.add(new BoardAuditRow(UUID.randomUUID(), "TASK_CREATED", admin.id(), at));
        assertTrue(JSON.readTree(auditLog(admin, space, "&page=199").body()).path("pageLimitReached").asBoolean());
        refused(auditExport(admin, space, "&format=csv"), 422, "AUDIT_EXPORT_LIMIT_EXCEEDED");
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void aWriteWhoseAuditRowFailsIsRolledBack() throws Exception {
        var owner = person();
        var guest = person();
        String space = createWorkspace(owner, "Audited Team").path("id").asText();
        String open = JSON.readTree(invite(owner, space, guest.email(), "MEMBER").body()).path("id").asText();
        String token = invitationToken(guest.email(), 1);
        String newcomer = newEmail();
        var admin = new JdbcTemplate(new DriverManagerDataSource(((DriverManagerDataSource) pool.getDataSource()).getUrl(),
                POSTGRES.getUsername(), POSTGRES.getPassword()));
        admin.execute("ALTER TABLE workspace_security_audit_events ADD CONSTRAINT test_no_audit CHECK (false) NOT VALID");
        try {
            assertEquals(500, patchSettings(owner, space, Map.of("name", "Unaudited")).statusCode());
            assertEquals(500, invite(owner, space, newcomer, "MEMBER").statusCode());
            assertEquals(500, revoke(owner, space, open).statusCode());
            assertEquals(500, accept(guest, token).statusCode());
        } finally {
            admin.execute("ALTER TABLE workspace_security_audit_events DROP CONSTRAINT test_no_audit");
        }
        assertEquals("Audited Team", settings(owner, space).path("name").asText());
        assertEquals(1, members(space));
        assertEquals(1, count("SELECT count(*) FROM workspace_invitations WHERE status = 'PENDING' AND workspace_id = '"
                + space + "'"));
        Thread.sleep(300);
        assertEquals(0, SMTP.to(newcomer).size(), "an invitation that was not saved was emailed");
        assertEquals(200, accept(guest, token).statusCode());
    }

    // --- Members, roles and ownership (slice W3.3) ---

    @Test
    void onlyTheOwnerManagesMembersAndEveryoneElseIsMasked() throws Exception {
        var owner = person();
        var admin = person();
        var member = person();
        var outsider = person();
        String space = createWorkspace(owner, "Members Team").path("id").asText();
        String elsewhere = createWorkspace(outsider, "Foreign Team").path("id").asText();
        join(space, admin, "ADMIN");
        join(space, member, "MEMBER");
        UUID unknown = UUID.randomUUID();

        // No session: nothing is read or written.
        assertEquals(401, role(null, space, member.id(), "ADMIN").statusCode());
        assertEquals(401, remove(null, space, member.id()).statusCode());
        assertEquals(401, transfer(null, space, member.id()).statusCode());

        // An admin cannot touch the owner, another member or their own role, and a member cannot leave.
        for (Person denied : List.of(admin, member, outsider)) {
            for (UUID target : List.of(owner.id(), admin.id(), member.id())) {
                refused(role(denied, space, target, "ADMIN"), 403, "WORKSPACE_PERMISSION_DENIED");
                refused(remove(denied, space, target), 403, "WORKSPACE_PERMISSION_DENIED");
            }
            refused(transfer(denied, space, denied.id()), 403, "WORKSPACE_PERMISSION_DENIED");
        }
        // A foreign workspace answers as one that does not exist.
        for (String hidden : List.of(elsewhere, unknown.toString())) {
            refused(role(owner, hidden, outsider.id(), "MEMBER"), 403, "WORKSPACE_PERMISSION_DENIED");
            refused(remove(owner, hidden, outsider.id()), 403, "WORKSPACE_PERMISSION_DENIED");
            refused(transfer(owner, hidden, member.id()), 403, "WORKSPACE_PERMISSION_DENIED");
        }
        // So does a member of another workspace.
        for (UUID stranger : List.of(outsider.id(), unknown)) {
            refused(role(owner, space, stranger, "ADMIN"), 404, "WORKSPACE_MEMBER_NOT_FOUND");
            refused(remove(owner, space, stranger), 404, "WORKSPACE_MEMBER_NOT_FOUND");
            var refused = transfer(owner, space, stranger);
            assertEquals(400, refused.statusCode());
            assertTrue(refused.body().contains("newOwnerId"), "the field must be named");
        }
        // The last owner can neither leave nor be lowered.
        refused(role(owner, space, owner.id(), "MEMBER"), 409, "WORKSPACE_OWNER_ROLE_IMMUTABLE");
        refused(remove(owner, space, owner.id()), 409, "WORKSPACE_OWNER_REMOVAL_FORBIDDEN");
        assertEquals(400, transfer(owner, space, owner.id()).statusCode());
        for (String invalid : List.of("OWNER", "NOT_A_ROLE")) {
            assertEquals(400, role(owner, space, member.id(), invalid).statusCode());
        }
        assertEquals(400, request(gateway, "PATCH", memberPath(space, member.id()) + "/role", owner.access(),
                Map.of()).statusCode());
        assertEquals(400, request(gateway, "POST", AUTH + "/workspaces/" + space + "/transfer-ownership",
                owner.access(), Map.of()).statusCode());

        assertEquals(Map.of(owner.id(), "OWNER", admin.id(), "ADMIN", member.id(), "MEMBER"), roles(space));
        assertEquals(Map.of(outsider.id(), "OWNER"), roles(elsewhere));
        assertEquals(List.of(), audit(space));
    }

    @Test
    void aRoleChangeOrRemovalIsSeenByEveryServiceOnTheNextRequest(CapturedOutput output) throws Exception {
        var owner = person();
        var guest = person();
        String space = createWorkspace(owner, "Leavers Team").path("id").asText();
        join(space, guest, "MEMBER");
        assertAccess(space, guest, "MEMBER");

        assertEquals(204, role(owner, space, guest.id(), "ADMIN").statusCode());
        assertAccess(space, guest, "ADMIN");
        assertEquals(200, request(gateway, "GET", invitations(space), guest.access(), null).statusCode());
        assertEquals(204, role(owner, space, guest.id(), "ADMIN").statusCode());
        assertEquals(List.of("WORKSPACE_MEMBER_ROLE_CHANGED"), audit(space), "the same role again is no change");

        assertEquals(204, role(owner, space, guest.id(), "MEMBER").statusCode());
        assertAccess(space, guest, "MEMBER");
        assertEquals(403, request(gateway, "GET", invitations(space), guest.access(), null).statusCode());
        assertEquals(403, patchSettings(guest, space, Map.of("name", "Taken")).statusCode());

        assertEquals(204, remove(owner, space, guest.id()).statusCode());
        assertAccess(space, guest, null);
        assertEquals(404, request(gateway, "GET", AUTH + "/workspaces/" + space + "/members", guest.access(), null)
                .statusCode());
        assertFalse(request(gateway, "GET", AUTH + "/workspaces", guest.access(), null).body().contains(space));
        assertEquals(200, request(gateway, "GET", AUTH + "/me", guest.access(), null).statusCode(),
                "a removed member keeps their account");
        refused(remove(owner, space, guest.id()), 404, "WORKSPACE_MEMBER_NOT_FOUND");
        assertEquals(Map.of(owner.id(), "OWNER"), roles(space));
        assertEquals(List.of("WORKSPACE_MEMBER_REMOVED", "WORKSPACE_MEMBER_ROLE_CHANGED",
                "WORKSPACE_MEMBER_ROLE_CHANGED"), audit(space));
        var removed = jdbc.queryForMap("SELECT actor_id, subject_id FROM workspace_security_audit_events "
                + "WHERE workspace_id = ? AND action = 'WORKSPACE_MEMBER_REMOVED'", UUID.fromString(space));
        assertEquals(Map.of("actor_id", owner.id(), "subject_id", guest.id()), removed);
        assertFalse(output.getAll().contains(guest.email()), "an address appeared in logs");
    }

    @Test
    void aTransferMakesTheOldOwnerAnAdminAtOnce() throws Exception {
        var owner = person();
        var heir = person();
        String space = createWorkspace(owner, "Heirs Team").path("id").asText();
        join(space, heir, "MEMBER");

        var done = transfer(owner, space, heir.id());
        assertEquals(200, done.statusCode());
        assertEquals("ADMIN", JSON.readTree(done.body()).path("role").asText());
        assertAccess(space, heir, "OWNER");
        assertAccess(space, owner, "ADMIN");
        refused(transfer(owner, space, heir.id()), 403, "WORKSPACE_PERMISSION_DENIED");
        refused(remove(owner, space, heir.id()), 403, "WORKSPACE_PERMISSION_DENIED");
        assertEquals(204, remove(heir, space, owner.id()).statusCode());
        assertAccess(space, owner, null);
        assertEquals(1, owned(heir));
        assertEquals(0, owned(owner));
        assertEquals(List.of("WORKSPACE_MEMBER_REMOVED", "WORKSPACE_OWNERSHIP_TRANSFERRED"), audit(space));
    }

    @Test
    void racingTransfersAndRemovalsLeaveExactlyOneOwner() throws Exception {
        for (int round = 0; round < 3; round++) {
            var owner = person();
            var first = person();
            var second = person();
            String space = createWorkspace(owner, "Race Team").path("id").asText();
            join(space, first, "MEMBER");
            join(space, second, "ADMIN");
            String path = AUTH + "/workspaces/" + space + "/transfer-ownership";
            var statuses = overlapping(space, () -> List.of(first, second).stream()
                    .map(heir -> sending("POST", path, owner, Map.of("newOwnerId", heir.id().toString()))).toList());
            assertEquals(List.of(200, 403), statuses.stream().sorted().toList());
            var heir = statuses.getFirst() == 200 ? first : second;
            assertOnlyOwner(space, heir);
            assertEquals("ADMIN", roles(space).get(owner.id()));
            assertEquals(List.of("WORKSPACE_OWNERSHIP_TRANSFERRED"), audit(space));

            // The heir is removed or lowered while they become the owner: one of the two comes too late.
            String other = createWorkspace(owner, "Second Race Team").path("id").asText();
            join(other, first, "MEMBER");
            var answers = overlapping(other, () -> List.of(
                    sending("POST", AUTH + "/workspaces/" + other + "/transfer-ownership", owner,
                            Map.of("newOwnerId", first.id().toString())),
                    sending("DELETE", memberPath(other, first.id()), owner, null)));
            int transferred = answers.getFirst();
            int removed = answers.getLast();
            if (transferred == 200) {
                assertTrue(List.of(403, 409).contains(removed), "removal answered " + removed);
                assertOnlyOwner(other, first);
            } else {
                assertEquals(List.of(400, 204), List.of(transferred, removed));
                assertOnlyOwner(other, owner);
            }
        }
    }

    @Test
    void aManagerCannotReturnThroughAnInvitationTheyMayNoLongerIssue() throws Exception {
        var owner = person();
        var manager = person();
        var alias = person();
        var other = person();
        String space = createWorkspace(owner, "Closed Door").path("id").asText();
        join(space, manager, "ADMIN");
        assertEquals(201, invite(manager, space, alias.email(), "MEMBER").statusCode());
        assertEquals(201, invite(owner, space, other.email(), "MEMBER").statusCode());
        String token = invitationToken(alias.email(), 1);
        assertEquals(204, remove(owner, space, manager.id()).statusCode());
        refused(accept(alias, token), 400, "INVITATION_INVALID");
        assertFalse(roles(space).containsKey(alias.id()));

        // The new owner removes nobody by accident: the invitation of the owner is still good.
        assertEquals(200, accept(other, invitationToken(other.email(), 1)).statusCode());

        // Lowered to member: no invitation stays. Lowered from owner to admin: only invitations for admins go.
        String second = createWorkspace(owner, "Lowered").path("id").asText();
        join(second, manager, "ADMIN");
        invite(manager, second, alias.email(), "MEMBER");
        String lowered = invitationToken(alias.email(), 2);
        assertEquals(204, role(owner, second, manager.id(), "MEMBER").statusCode());
        refused(accept(alias, lowered), 400, "INVITATION_INVALID");
        invite(owner, second, alias.email(), "ADMIN");
        invite(owner, second, other.email(), "MEMBER");
        assertEquals(200, transfer(owner, second, manager.id()).statusCode());
        refused(accept(alias, invitationToken(alias.email(), 3)), 400, "INVITATION_INVALID");
        assertEquals(200, accept(other, invitationToken(other.email(), 2)).statusCode());
        assertEquals(2, audit(second).stream().filter("WORKSPACE_INVITATION_REVOKED"::equals).count());
    }

    @Test
    void memberChangesAreLimitedPerActorAndRolledBackWithoutTheirAuditRow() throws Exception {
        var owner = person();
        var guest = person();
        String space = createWorkspace(owner, "Audited Members").path("id").asText();
        join(space, guest, "MEMBER");
        var admin = new JdbcTemplate(new DriverManagerDataSource(((DriverManagerDataSource) pool.getDataSource()).getUrl(),
                POSTGRES.getUsername(), POSTGRES.getPassword()));
        admin.execute("ALTER TABLE workspace_security_audit_events ADD CONSTRAINT test_no_audit CHECK (false) NOT VALID");
        try {
            assertEquals(500, role(owner, space, guest.id(), "ADMIN").statusCode());
            assertEquals(500, remove(owner, space, guest.id()).statusCode());
            assertEquals(500, transfer(owner, space, guest.id()).statusCode());
        } finally {
            admin.execute("ALTER TABLE workspace_security_audit_events DROP CONSTRAINT test_no_audit");
        }
        assertEquals(Map.of(owner.id(), "OWNER", guest.id(), "MEMBER"), roles(space));

        clearRateLimits();
        for (int i = 0; i < 60; i++) {
            assertEquals(204, role(owner, space, guest.id(), "MEMBER").statusCode());
        }
        refused(role(owner, space, guest.id(), "ADMIN"), 429, "RATE_LIMIT_EXCEEDED");
        refused(remove(owner, space, guest.id()), 429, "RATE_LIMIT_EXCEEDED");
        for (int i = 0; i < 10; i++) {
            assertEquals(400, transfer(owner, space, owner.id()).statusCode());
        }
        refused(transfer(owner, space, guest.id()), 429, "RATE_LIMIT_EXCEEDED");
        assertEquals(Map.of(owner.id(), "OWNER", guest.id(), "MEMBER"), roles(space));
    }

    @Test
    void signInMemberChangesAndSignOutNeverWaitForBoard() throws Exception {
        var owner = person();
        var guest = person();
        String space = createWorkspace(owner, "Boardless Team").path("id").asText();
        join(space, guest, "MEMBER");
        UUID board = UUID.randomUUID();
        BOARDS.put(board, UUID.fromString(space));
        assertEquals(200, patchSettings(owner, space, Map.of("defaultBoardId", board.toString())).statusCode());

        BOARD_READS.clear();
        BOARD_STATE.set(BoardState.FAILING);
        clearRateLimits();
        var session = credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(owner.email())));
        var signedIn = new Person(owner.id(), owner.email(), session.access());
        assertEquals(204, role(signedIn, space, guest.id(), "ADMIN").statusCode());
        assertEquals(200, transfer(signedIn, space, guest.id()).statusCode());
        assertEquals(204, remove(guest, space, owner.id()).statusCode());
        assertAccess(space, owner, null);
        assertEquals(204, request(gateway, "POST", AUTH + "/logout", null,
                Map.of("refreshToken", session.refresh())).statusCode());
        assertEquals(401, request(gateway, "GET", AUTH + "/me", session.access(), null).statusCode());
        assertEquals(List.of(), BOARD_READS, "an account or member step called Board");
        assertEquals(board, jdbc.queryForObject("SELECT default_board_id FROM workspaces WHERE id = ?", UUID.class,
                UUID.fromString(space)), "the default board stays, as in the monolith");
    }

    // --- Access tokens and GitHub accounts (slice W3.4) ---

    @Test
    void anAccessTokenIsShownOnceAndManagedOnlyByItsOwner(CapturedOutput output) throws Exception {
        var owner = person();
        var other = person();
        String tokens = AUTH + "/tokens";
        for (String route : List.of("POST " + tokens, "GET " + tokens, "DELETE " + tokens + "/" + UUID.randomUUID())) {
            String[] call = route.split(" ");
            assertEquals(401, request(gateway, call[0], call[1], null, "POST".equals(call[0])
                    ? Map.of("name", "anonymous") : null).statusCode(), route);
        }
        for (var invalid : List.of(Map.of("name", " "), Map.of("name", "<b></b>"), Map.of("name", "x".repeat(101)),
                Map.of("name", "ok", "expiresInDays", "0"), Map.of("name", "ok", "expiresInDays", "366"))) {
            assertEquals(400, request(gateway, "POST", tokens, owner.access(), invalid).statusCode());
        }
        assertEquals(0, accessTokens(owner, "true"));

        var created = request(gateway, "POST", tokens, owner.access(),
                Map.of("name", " Cursor <b>laptop</b> ", "expiresInDays", "30"));
        assertEquals(201, created.statusCode());
        assertEquals("no-store", created.headers().firstValue("Cache-Control").orElse(""));
        var body = JSON.readTree(created.body());
        String raw = body.path("token").asText();
        String id = body.path("id").asText();
        assertTrue(raw.matches("dfp_[0-9a-f]{12}[A-Za-z0-9_-]{43}"), "unexpected token format");
        assertEquals("Cursor laptop", body.path("name").asText());
        var row = jdbc.queryForMap("SELECT * FROM personal_access_tokens WHERE id = ?", UUID.fromString(id));
        assertEquals(sha256(raw), row.get("token_hash"));
        assertTrue(row.values().stream().noneMatch(value -> value != null && value.toString().contains(raw)));

        var listed = request(gateway, "GET", tokens, owner.access(), null);
        assertEquals(200, listed.statusCode());
        assertEquals(1, JSON.readTree(listed.body()).size());
        assertEquals(raw.substring(0, 16), JSON.readTree(listed.body()).get(0).path("tokenPrefix").asText());
        assertFalse(listed.body().contains(raw) || listed.body().contains(sha256(raw)), "the list reveals the token");

        assertEquals("[]", request(gateway, "GET", tokens, other.access(), null).body());
        refused(request(gateway, "DELETE", tokens + "/" + id, other.access(), null), 404, "ACCESS_TOKEN_NOT_FOUND");
        assertEquals(1, accessTokens(owner, "revoked_at IS NULL"));
        assertEquals(204, request(gateway, "DELETE", tokens + "/" + id, owner.access(), null).statusCode());
        refused(request(gateway, "DELETE", tokens + "/" + id, owner.access(), null), 404, "ACCESS_TOKEN_NOT_FOUND");
        assertEquals("[]", request(gateway, "GET", tokens, owner.access(), null).body());
        assertFalse(output.getAll().contains(raw), "an access token appeared in logs");
    }

    @Test
    void aLiveAccessTokenOpensNoRestRouteAndNoSocket() throws Exception {
        var owner = person();
        String space = createWorkspace(owner, "Token Team").path("id").asText();
        String raw = accessToken(owner, "cli");
        int families = count("SELECT count(*) FROM auth_session_families");
        // Public routes read no bearer at all. Every other open Auth route must refuse the token.
        var open = List.of("/login", "/refresh", "/logout", "/providers", "/oauth/github/authorize",
                "/oauth/github/callback", "/oauth/exchange", "/oauth/mobile/exchange", "/mfa/challenge/verify",
                "/register", "/verify-email", "/resend-verification", "/forgot-password", "/reset-password",
                "/invitations/preview");
        int checked = 0;
        for (var route : AppendixDRouteMatrix.ENTRIES) {
            if (route.owner() != ServiceOwner.AUTH || route.disposition() != RouteDisposition.REQUIRED
                    || open.contains(route.pathTemplate().replaceFirst("^" + AUTH, ""))) {
                continue;
            }
            String path = route.pathTemplate().replace("{workspaceId}", space)
                    .replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
            var body = "GET".equals(route.method()) ? null : Map.of("intent", "LINK", "codeChallengeMethod", "S256",
                    "codeChallenge", s256(newVerifier()), "redirectUri", MOBILE_REDIRECT, "state", "a".repeat(24));
            assertEquals(401, request(gateway, route.method(), path, raw, body).statusCode(),
                    route.method() + " " + path);
            checked++;
        }
        assertTrue(checked >= 25, "only " + checked + " routes were checked");
        // Board, GitCI and Notification ask for access on every request, the gateway for each STOMP CONNECT.
        for (String caller : List.of("gateway", "board", "gitci", "notification")) {
            for (String path : List.of("/internal/auth/session", "/internal/auth/workspaces/" + space + "/access")) {
                assertEquals(401, request(AuthSplitHttpIntegrationTest.owner, "GET", path, raw, null,
                        signed(caller, "GET", path, raw, null, null)).statusCode(), caller + " " + path);
            }
        }
        assertEquals(1, accessTokens(owner, "revoked_at IS NULL AND last_used_at IS NULL"));
        assertEquals(families, count("SELECT count(*) FROM auth_session_families"));
    }

    @Test
    void accessTokensKeepTheirQuotaAndTheirCreationLimit() throws Exception {
        var owner = person();
        String tokens = AUTH + "/tokens";
        for (String state : List.of("now() + interval '1 day', NULL", "NULL, now()", "now() - interval '1 day', NULL")) {
            // Nine live tokens. Revoked and expired ones do not count.
            jdbc.update("""
                    INSERT INTO personal_access_tokens(user_id, name, token_prefix, token_hash, created_at, expires_at,
                        revoked_at)
                    SELECT ?, 'seed', 'dfp_' || substr(md5(gen_random_uuid()::text), 1, 12),
                        encode(sha256(gen_random_uuid()::text::bytea), 'hex'), now() - interval '2 days', %s
                    FROM generate_series(1, 9)
                    """.formatted(state), owner.id());
        }
        var requests = new ArrayList<CompletableFuture<HttpResponse<String>>>();
        for (int i = 0; i < 2; i++) {
            requests.add(HTTP.sendAsync(httpRequest(gateway, "POST", tokens, owner.access(), Map.of("name", "last"),
                    Map.of()), HttpResponse.BodyHandlers.ofString()));
        }
        assertEquals(List.of(201, 409),
                requests.stream().map(CompletableFuture::join).map(HttpResponse::statusCode).sorted().toList());
        for (int i = 3; i <= 10; i++) {
            refused(request(gateway, "POST", tokens, owner.access(), Map.of("name", "more")), 409, "TOKEN_LIMIT_REACHED");
        }
        refused(request(gateway, "POST", tokens, owner.access(), Map.of("name", "more")), 429, "RATE_LIMIT_EXCEEDED");
        assertEquals(10, accessTokens(owner, "revoked_at IS NULL AND (expires_at IS NULL OR expires_at > now())"));
    }

    @Test
    void aFirstGitHubSignInCreatesOneAccountThatTheIdentityKeeps() throws Exception {
        long web = githubAccount("new-" + newEmail());
        var session = webSignIn(web);
        String email = GITHUB_EMAILS.get(web);
        var me = JSON.readTree(request(gateway, "GET", AUTH + "/me", session.access(), null).body());
        assertEquals(email, me.path("email").asText());
        assertEquals(1, count("SELECT count(*) FROM users WHERE email = '" + email
                + "' AND status = 'ACTIVE' AND password_hash IS NULL AND email_verified_at IS NOT NULL"));
        assertEquals(1, identities(web));

        // The identity, not the address, finds the account again. Losing every verified address changes nothing.
        GITHUB_EMAILS.put(web, newEmail());
        var again = webSignIn(web);
        assertEquals(me.path("id"), JSON.readTree(request(gateway, "GET", AUTH + "/me", again.access(), null).body())
                .path("id"));
        GITHUB_UNVERIFIED.add(web);
        webSignIn(web);
        assertEquals(1, count("SELECT count(*) FROM users WHERE id = '" + me.path("id").asText() + "' AND email = '"
                + email + "'"));

        clearRateLimits();
        long mobile = githubAccount(newEmail());
        String verifier = newVerifier();
        String code = mobileCode(callback(mobileStart("LOGIN", verifier, null), mobile, Map.of()));
        credentials(request(gateway, "POST", AUTH + "/oauth/mobile/exchange", null, proof(code, verifier)));
        assertEquals(1, identities(mobile));

        assertEquals(0, OPEN_TRANSACTIONS.get(), "GitHub was called inside a database transaction");

        long raced = githubAccount(newEmail());
        var first = startWeb("/oauth/github/authorize", null);
        var second = startWeb("/oauth/github/authorize", null);
        var results = List.of(first, second).stream().map(start -> CompletableFuture.supplyAsync(() -> {
            try {
                return location(callback(start, raced, bindingOf(start)));
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        })).toList();
        for (var result : results) {
            assertTrue(result.join().startsWith("https://split.example.test/oauth/github/callback#code="));
        }
        assertEquals(1, count("SELECT count(*) FROM users WHERE email = '" + GITHUB_EMAILS.get(raced) + "'"));
    }

    @Test
    void anUnverifiedOrDisposableGitHubEmailCreatesNothingAndAKnownOneIsNeverTakenOver() throws Exception {
        var known = person();
        String pending = newEmail();
        assertEquals(201, register(gateway, pending, Map.of()).statusCode());
        String token = verificationToken(pending, 1);
        int users = count("SELECT count(*) FROM users");
        int families = count("SELECT count(*) FROM auth_session_families");

        long unverified = githubAccount(newEmail());
        GITHUB_UNVERIFIED.add(unverified);
        long disposable = githubAccount("someone-" + UUID.randomUUID() + "@mailinator.com");
        long collides = githubAccount(newEmail() + "," + known.email());
        // Only the primary address may replace a sign-up that nobody confirmed.
        long secondary = githubAccount(known.email() + "," + pending);
        var expected = Map.of(unverified, "GITHUB_EMAIL_UNVERIFIED", disposable, "EMAIL_DOMAIN_REJECTED",
                collides, "GITHUB_ACCOUNT_LINK_REQUIRED", secondary, "GITHUB_ACCOUNT_LINK_REQUIRED");
        for (var attempt : expected.entrySet()) {
            clearRateLimits();
            var web = startWeb("/oauth/github/authorize", null);
            assertEquals("https://split.example.test/login?error=" + attempt.getValue(),
                    location(callback(web, attempt.getKey(), bindingOf(web))));
            var mobile = callback(mobileStart("LOGIN", newVerifier(), null), attempt.getKey(), Map.of());
            assertEquals(attempt.getValue(), field(URI.create(location(mobile)).getRawQuery(), "error"));
            assertEquals(0, identities(attempt.getKey()));
        }
        assertEquals(users, count("SELECT count(*) FROM users"));
        assertEquals(families, count("SELECT count(*) FROM auth_session_families"));

        // GitHub proved the mailbox, so the never-verified sign-up gives way, with its link and its password.
        UUID replaced = jdbc.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, pending);
        webSignIn(githubAccount(pending));
        assertEquals(users, count("SELECT count(*) FROM users"));
        assertEquals(0, count("SELECT count(*) FROM users WHERE id = '" + replaced + "'"));
        assertEquals(0, count("SELECT count(*) FROM verification_tokens WHERE user_id = '" + replaced + "'"));
        refused(verifyEmail(token, newPassword()), 400, "VERIFICATION_TOKEN_INVALID");
        assertEquals(401, request(gateway, "POST", AUTH + "/login", null, signIn(pending, NEW_PASSWORD)).statusCode());

        // A secondary address proves nothing about the sign-up that uses it.
        String untouched = newEmail();
        assertEquals(201, register(gateway, untouched, Map.of()).statusCode());
        String confirmation = verificationToken(untouched, 1);
        webSignIn(githubAccount(newEmail() + "," + untouched));
        assertEquals(1, count("SELECT count(*) FROM users WHERE email = '" + untouched + "' AND email_verified_at IS NULL"));
        assertEquals(200, verifyEmail(confirmation, newPassword()).statusCode());
    }

    @Test
    void theWebLinkNeedsItsOwnStateAndCookieOnceAndNeverRedirectsElsewhere(CapturedOutput output) throws Exception {
        var owner = person();
        var other = person();
        assertEquals(401, request(gateway, "POST", AUTH + "/oauth/github/link", null, null).statusCode());
        long github = githubAccount("work-" + newEmail());
        var start = startWeb("/oauth/github/link", owner);
        var foreign = startWeb("/oauth/github/link", other);
        String authorizeUrl = JSON.readTree(start.body()).path("authorizationUrl").asText();
        assertEquals("https://split.example.test/api/v1/auth/oauth/github/callback",
                authorization(start, "redirect_uri"));

        String page = "https://split.example.test/account?";
        String invalid = page + "error=OAUTH_STATE_INVALID";
        // Without the cookie, or with the cookie of another browser, the state is spent and nothing is linked.
        assertEquals(invalid, location(callback(startWeb("/oauth/github/link", owner), github, Map.of())));
        assertEquals(invalid, location(callback(startWeb("/oauth/github/link", owner), github, bindingOf(foreign))));
        String expired = authorization(foreign, "state");
        jdbc.update("UPDATE oauth_flows SET expires_at = now() - interval '1 minute' WHERE state_hash = ?",
                sha256(expired));
        assertEquals(invalid, location(callback(foreign, github, bindingOf(foreign))));
        assertEquals(0, identities(github));

        // Parameters that name another target are ignored.
        String state = authorization(start, "state");
        String code = providerCode(start, github);
        String target = "&redirect_uri=https%3A%2F%2Fevil.example&redirectUri=%2F%2Fevil.example&returnTo=%2F%2Fevil.example";
        String callback = AUTH + "/oauth/github/callback?state=" + state + "&code=" + code + target;
        var linked = request(gateway, "GET", callback, null, null, bindingOf(start));
        assertEquals(page + "linked=github", location(linked));
        assertEquals("no-referrer", linked.headers().firstValue("Referrer-Policy").orElse(""));
        assertTrue(linked.headers().allValues("Set-Cookie").stream()
                .anyMatch(cookie -> cookie.startsWith("devflow_oauth_binding=;")), "the binding cookie stays");
        assertEquals(1, identities(github));
        var methods = JSON.readTree(request(gateway, "GET", AUTH + "/me/sign-in-methods", owner.access(), null).body());
        assertTrue(methods.path("hasPassword").asBoolean());
        assertEquals("split-user", methods.path("github").path("login").asText());

        // The same callback again reaches neither GitHub nor the account.
        GITHUB_CODES.put(code, githubAccount(newEmail()));
        // The state is gone, so Auth no longer knows that this was a link.
        assertTrue(location(request(gateway, "GET", callback, null, null, bindingOf(start)))
                .startsWith("https://split.example.test/"));
        assertTrue(GITHUB_CODES.containsKey(code), "a replayed state reached GitHub");
        GITHUB_CODES.remove(code);

        refused(request(gateway, "POST", AUTH + "/oauth/github/link", owner.access(), null), 409, "GITHUB_ALREADY_LINKED");
        clearRateLimits();
        var taken = startWeb("/oauth/github/link", other);
        assertEquals(page + "error=GITHUB_IDENTITY_IN_USE", location(callback(taken, github, bindingOf(taken))));
        var cancelled = startWeb("/oauth/github/link", other);
        assertEquals(page + "error=OAUTH_CANCELLED", location(request(gateway, "GET", AUTH
                + "/oauth/github/callback?error=access_denied&state=" + authorization(cancelled, "state"), null, null,
                bindingOf(cancelled))));
        assertEquals(0, count("SELECT count(*) FROM user_identities WHERE user_id = '" + other.id() + "'"));
        assertEquals(0, OPEN_TRANSACTIONS.get(), "GitHub was called inside a database transaction");
        assertEquals(List.of(), SMTP.to(owner.email()), "the monolith sends no message for a link");
        for (String secret : List.of(state, code, authorizeUrl, bindingOf(start).get("Cookie").split("=", 2)[1])) {
            assertFalse(output.getAll().contains(secret), "an OAuth credential appeared in logs");
        }
    }

    @Test
    void aWebLinkOrConfirmationDiesWithTheSessionThatStartedIt() throws Exception {
        String invalid = "https://split.example.test/account?error=OAUTH_STATE_INVALID";
        var revocations = List.of("reset", "change", "logout", "single", "others", "version");
        for (String revocation : revocations) {
            var person = person();
            var second = credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(person.email())));
            long github = githubAccount(newEmail());
            var start = startWeb("/oauth/github/link", person);
            switch (revocation) {
                case "reset" -> assertEquals(200, resetPassword(resetToken(person.email(), 1), newPassword()).statusCode());
                case "change" -> assertEquals(200, request(gateway, "POST", AUTH + "/change-password", person.access(),
                        Map.of("currentPassword", PASSWORD, "newPassword", newPassword())).statusCode());
                case "logout" -> assertEquals(204, request(gateway, "DELETE", AUTH + "/me/sessions/"
                        + currentSession(person), person.access(), null).statusCode());
                case "single" -> assertEquals(204, request(gateway, "DELETE", AUTH + "/me/sessions/"
                        + currentSession(person), second.access(), null).statusCode());
                case "others" -> assertEquals(204, request(gateway, "DELETE", AUTH + "/me/sessions", second.access(),
                        null).statusCode());
                default -> jdbc.update("UPDATE users SET token_version = token_version + 1 WHERE id = ?", person.id());
            }
            assertEquals(invalid, location(callback(start, github, bindingOf(start))), revocation);
            assertEquals(0, identities(github), revocation);
        }

        // Another session of the same account keeps its own link.
        var person = person();
        var second = credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(person.email())));
        long github = githubAccount(newEmail());
        var start = startWeb("/oauth/github/link", person);
        assertEquals(204, request(gateway, "POST", AUTH + "/logout", null,
                Map.of("refreshToken", second.refresh())).statusCode());
        assertEquals("https://split.example.test/account?linked=github",
                location(callback(start, github, bindingOf(start))));

        // A web confirmation issues no grant after its session ended.
        jdbc.update("UPDATE users SET password_hash = NULL WHERE id = ?", person.id());
        var confirmed = startWeb("/oauth/github/reauth", person);
        assertTrue(location(callback(confirmed, github, bindingOf(confirmed)))
                .startsWith("https://split.example.test/account#reauth="));
        var confirmation = startWeb("/oauth/github/reauth", person);
        assertEquals(204, request(gateway, "DELETE", AUTH + "/me/sessions/" + currentSession(person), person.access(),
                null).statusCode());
        assertEquals(invalid, location(callback(confirmation, github, bindingOf(confirmation))));
    }

    @Test
    void aMobileLinkDiesWithAPasswordResetOrANewTokenVersion() throws Exception {
        var completions = owner.getBean(io.devflow.auth.internal.oauth.MobileOAuthCompletionService.class);
        for (String revocation : List.of("reset", "version")) {
            var person = person();
            var principal = session(new Credentials(person.access(), null));
            long github = githubAccount(person.email());
            String verifier = newVerifier();
            String code = mobileCode(callback(mobileStart("LINK", verifier, person.access()), github, Map.of()));
            if ("reset".equals(revocation)) {
                assertEquals(200, resetPassword(resetToken(person.email(), 1), newPassword()).statusCode());
            } else {
                jdbc.update("UPDATE users SET token_version = token_version + 1 WHERE id = ?", person.id());
            }
            assertEquals(401, request(gateway, "POST", AUTH + "/oauth/mobile/complete", person.access(),
                    proof(code, verifier)).statusCode(), revocation);
            assertEquals("SESSION_INACTIVE", refusedCompletion(completions, principal, code, verifier), revocation);
            assertEquals(0, identities(github), revocation);
        }
    }

    @Test
    void aMobileLinkStillNeedsTheAccountEmailWhileTheWebLinkFollowsTheMonolith() throws Exception {
        var person = person();
        long github = githubAccount("unrelated-" + newEmail());
        String verifier = newVerifier();
        String code = mobileCode(callback(mobileStart("LINK", verifier, person.access()), github, Map.of()));
        refused(request(gateway, "POST", AUTH + "/oauth/mobile/complete", person.access(), proof(code, verifier)),
                400, "GITHUB_EMAIL_UNVERIFIED");
        assertEquals(0, identities(github));

        linkGitHub(person, github);
        assertEquals(1, identities(github));
        // A verified GitHub address now counts as the invited one.
        var host = person();
        String space = createWorkspace(host, "GitHub Team").path("id").asText();
        String work = GITHUB_EMAILS.get(github);
        invite(host, space, work, "MEMBER");
        assertEquals(200, accept(person, invitationToken(work, 1)).statusCode());
    }

    @Test
    void unlinkingEndsEverySessionTokenAndHandoffOfThatAccountOnly(CapturedOutput output) throws Exception {
        var owner = person();
        var other = person();
        refused(request(gateway, "DELETE", AUTH + "/identities/github", owner.access(), null), 404, "GITHUB_NOT_LINKED");
        assertEquals(401, request(gateway, "DELETE", AUTH + "/identities/github", null, null).statusCode());
        long github = githubAccount(newEmail());
        linkGitHub(owner, github);
        linkGitHub(other, githubAccount(newEmail()));
        accessToken(owner, "cli");
        accessToken(other, "cli");
        var signedIn = credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(owner.email())));
        var login = startWeb("/oauth/github/authorize", null);
        var pending = callback(login, github, bindingOf(login));
        String handoff = field(URI.create(location(pending)).getRawFragment(), "code");

        var calls = List.of(owner.access(), signedIn.access()).stream().map(access -> CompletableFuture.supplyAsync(() -> {
            try {
                return request(gateway, "DELETE", AUTH + "/identities/github", access, null).statusCode();
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        })).toList();
        var statuses = calls.stream().map(CompletableFuture::join).sorted().toList();
        assertEquals(204, statuses.getFirst());
        // The loser either waited for the row or came after its session had ended.
        assertTrue(List.of(401, 404).contains(statuses.getLast()), "statuses " + statuses);

        assertEquals(0, identities(github));
        assertEquals(0, accessTokens(owner, "revoked_at IS NULL"));
        for (String access : List.of(owner.access(), signedIn.access())) {
            assertEquals(401, request(gateway, "GET", AUTH + "/me", access, null).statusCode());
            assertEquals(401, internalSession(access).statusCode());
        }
        assertEquals(401, request(gateway, "POST", AUTH + "/refresh", null,
                Map.of("refreshToken", signedIn.refresh())).statusCode());
        refused(request(gateway, "POST", AUTH + "/oauth/exchange", null, Map.of("code", handoff), Map.of("Cookie",
                cookie(pending, "devflow_oauth_handoff", "SameSite=Strict", "/api/v1/auth/oauth/exchange"))),
                400, "OAUTH_HANDOFF_INVALID");
        credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(owner.email())));

        assertEquals(200, request(gateway, "GET", AUTH + "/me", other.access(), null).statusCode());
        assertEquals(1, accessTokens(other, "revoked_at IS NULL"));
        assertEquals(1, count("SELECT count(*) FROM user_identities WHERE user_id = '" + other.id() + "'"));
        assertEquals(List.of(), SMTP.to(owner.email()), "the monolith sends no message for an unlink");
        assertTrue(output.getAll().contains("User " + owner.id() + " unlinked their GitHub account"));
    }

    @Test
    void theLastSignInMethodCannotBeUnlinkedUntilAPasswordExists() throws Exception {
        String email = newEmail();
        long github = githubAccount(email);
        var session = webSignIn(github);
        var requests = new ArrayList<CompletableFuture<HttpResponse<String>>>();
        for (int i = 0; i < 2; i++) {
            requests.add(HTTP.sendAsync(httpRequest(gateway, "DELETE", AUTH + "/identities/github", session.access(), null,
                    Map.of()), HttpResponse.BodyHandlers.ofString()));
        }
        for (var answer : requests) refused(answer.join(), 409, "LAST_SIGN_IN_METHOD");
        assertEquals(1, identities(github));
        assertEquals(200, request(gateway, "GET", AUTH + "/me", session.access(), null).statusCode());

        String password = newPassword();
        assertEquals(200, resetPassword(resetToken(email, 1), password).statusCode());
        assertEquals(1, identities(github), "setting a password removed the link");
        var withPassword = credentials(request(gateway, "POST", AUTH + "/login", null, signIn(email, password)));
        assertEquals(204, request(gateway, "DELETE", AUTH + "/identities/github", withPassword.access(), null).statusCode());
        assertEquals(0, identities(github));
        credentials(request(gateway, "POST", AUTH + "/login", null, signIn(email, password)));
    }

    @Test
    void withoutGitHubSettingsTheProviderIsOffAndItsRoutesAreMissing() throws Exception {
        var args = java.util.Arrays.stream(authArguments).filter(arg -> !arg.startsWith("--devflow.oauth.github."))
                .toArray(String[]::new);
        String access = person().access();
        try (var plain = start("auth", args)) {
            String providers = AUTH + "/providers";
            var listed = request(plain, "GET", providers, null, null,
                    signed("gateway", "GET", providers, null, null, Instant.now().plusSeconds(2)));
            assertEquals(200, listed.statusCode());
            assertFalse(JSON.readTree(listed.body()).path("github").path("enabled").asBoolean());
            var body = Map.of("code", "abc", "codeVerifier", newVerifier(), "codeChallengeMethod", "S256",
                    "codeChallenge", s256(newVerifier()), "redirectUri", MOBILE_REDIRECT, "state", "a".repeat(24));
            for (String route : List.of("POST /oauth/github/authorize", "POST /oauth/github/link",
                    "POST /oauth/github/reauth", "GET /oauth/github/callback?code=c&state=s", "POST /oauth/exchange",
                    "POST /oauth/mobile/authorize", "POST /oauth/mobile/exchange", "POST /oauth/mobile/complete")) {
                String[] call = route.split(" ");
                var sent = "GET".equals(call[0]) ? null : body;
                assertEquals(404, request(plain, call[0], AUTH + call[1], access, sent, signed("gateway", call[0],
                        AUTH + call[1], access, sent, Instant.now().plusSeconds(5))).statusCode(), route);
            }
        }
    }

    @Test
    void onlyTheGatewayCanCheckAnAccessTokenForMcp(CapturedOutput output) throws Exception {
        var approved = mcpPerson();
        String raw = accessToken(approved, "mcp");
        UUID id = tokenId(raw);

        var accepted = mcpCheck("gateway", raw);

        assertEquals(200, accepted.statusCode());
        assertEquals("no-store", accepted.headers().firstValue("Cache-Control").orElse(""));
        var body = JSON.readTree(accepted.body());
        assertEquals(java.util.Set.of("actorUserId", "tokenId", "scopes", "expiresAt"),
                JSON.convertValue(body, Map.class).keySet());
        assertEquals(mcpUser.toString(), body.path("actorUserId").asText());
        assertEquals(id.toString(), body.path("tokenId").asText());
        assertEquals("[\"mcp\"]", body.path("scopes").toString());
        assertTrue(Instant.parse(body.path("expiresAt").asText()).isBefore(Instant.now().plusSeconds(2)));
        assertEquals(1, accessTokens(approved, "id = '" + id + "' AND last_used_at IS NOT NULL"));

        for (String caller : List.of("ai", "board", "gitci", "notification", "auth")) {
            assertEquals(403, mcpCheck(caller, raw).statusCode(), caller);
        }
        assertEquals(403, request(owner, "GET", MCP_CHECK, raw, null).statusCode());
        assertEquals(403, request(owner, "GET", MCP_CHECK, raw, null,
                signed("gateway", "GET", MCP_CHECK, raw, null, null)).statusCode(), "no deadline");
        assertEquals(503, request(owner, "GET", MCP_CHECK, raw, null,
                signed("gateway", "GET", MCP_CHECK, raw, null, Instant.now().minusSeconds(1))).statusCode());
        assertEquals(404, request(gateway, "GET", MCP_CHECK, raw, null).statusCode());
        assertFalse(output.getAll().contains(raw), "an access token appeared in logs");
    }

    @Test
    void everyUnusableMcpCredentialGetsTheSameAnswer() throws Exception {
        var approved = mcpPerson();
        var unapproved = person();
        String revoked = accessToken(approved, "revoked");
        String expired = accessToken(approved, "expired");
        String live = accessToken(approved, "live");
        jdbc.update("UPDATE personal_access_tokens SET revoked_at = now() WHERE id = ?", tokenId(revoked));
        jdbc.update("""
                UPDATE personal_access_tokens SET created_at = now() - interval '2 days', expires_at = now() - interval '1 second'
                WHERE id = ?
                """, tokenId(expired));
        var session = credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(MCP_EMAIL)));

        var answers = new java.util.HashSet<String>();
        for (String credential : List.of(revoked, expired, accessToken(unapproved, "unapproved"),
                live.substring(0, live.length() - 1) + (live.endsWith("A") ? "B" : "A"),
                "dfp_" + "0".repeat(55), "dfp_", session.access(), session.refresh())) {
            var refused = mcpCheck("gateway", credential);
            assertEquals(401, refused.statusCode());
            answers.add(refused.body());
        }
        assertEquals(1, answers.size(), "the answers differ");
        assertEquals(401, mcpCheck("gateway", null).statusCode());

        assertEquals(200, mcpCheck("gateway", live).statusCode());
        try {
            jdbc.update("UPDATE users SET status = 'PENDING_VERIFICATION' WHERE id = ?", mcpUser);
            assertEquals(401, mcpCheck("gateway", live).statusCode());
        } finally {
            jdbc.update("UPDATE users SET status = 'ACTIVE' WHERE id = ?", mcpUser);
        }
        assertEquals(1, accessTokens(unapproved, "last_used_at IS NULL"), "an unapproved token was used");
    }

    @Test
    void mcpChecksKeepTheMonolithsLimits() throws Exception {
        var approved = mcpPerson();
        String raw = accessToken(approved, "busy");
        String unapproved = accessToken(person(), "unapproved");
        clearRateLimits();
        int failures = 0;
        HttpResponse<String> last;
        while ((last = mcpCheck("gateway", unapproved)).statusCode() == 401 && failures < 40) failures++;
        assertTrue(failures >= 20 && failures < 40, failures + " failures");
        assertEquals(429, last.statusCode());
        assertTrue(Integer.parseInt(last.headers().firstValue("Retry-After").orElseThrow()) > 0);

        // Another person's failures do not lock out a good token, which has a limit of its own.
        int uses = 0;
        while ((last = mcpCheck("gateway", raw)).statusCode() == 200 && uses < 500) uses++;
        assertTrue(uses >= 300 && uses < 500, uses + " uses");
        assertEquals(429, last.statusCode());
    }

    @Test
    void mcpReadsAnswerOnlyWhileTheTokenIsLiveAndOnlyTheirOwnCaller() throws Exception {
        var approved = mcpPerson();
        var unapproved = person();
        UUID token = tokenId(accessToken(approved, "reads"));
        UUID foreignToken = tokenId(accessToken(unapproved, "reads"));
        String own = createWorkspace(approved, "Own \"team\"").path("id").asText();
        String shared = createWorkspace(unapproved, "Shared").path("id").asText();
        String foreign = createWorkspace(unapproved, "Foreign").path("id").asText();
        join(shared, approved, "MEMBER");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var reader = new JdbcTemplate(pool);
        var approval = McpApproval.parse(mcpUser.toString());
        ScopedReads.registerHandler(server, "auth", gatewayKey, path ->
                AuthApplication.ownerRead(reader, new AuthMembershipReads(pool), approval, path));
        server.start();
        try {
            var origin = "http://127.0.0.1:" + server.getAddress().getPort();
            var gatewayReads = new ScopedReads("gateway", gatewayKey, name -> origin);
            var ai = new ScopedReads("ai", gatewayKey, name -> origin);
            String live = "mcp-token/" + token + "/" + mcpUser;
            String spaces = "mcp-workspaces/" + token + "/" + mcpUser;

            assertEquals("true", gatewayReads.get("auth", live));
            var listed = JSON.readTree(ai.get("auth", spaces));
            assertEquals(List.of(own, shared), List.of(listed.path(0).path("id").asText(), listed.path(1).path("id").asText()));
            assertEquals("Own \"team\"", listed.path(0).path("name").asText());
            assertEquals(2, listed.size());
            assertTrue(ai.member(UUID.fromString(shared), mcpUser));
            assertFalse(ai.member(UUID.fromString(foreign), mcpUser));

            for (var wrong : List.of(List.of(ai, live), List.of(gatewayReads, spaces),
                    List.of(new ScopedReads("board", gatewayKey, name -> origin), spaces),
                    List.of(gatewayReads, "member-names/" + token + "/" + mcpUser + "/" + shared + "/" + mcpUser))) {
                org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                        () -> ((ScopedReads) wrong.get(0)).get("auth", (String) wrong.get(1)), wrong.get(1).toString());
            }

            jdbc.update("UPDATE users SET full_name = 'Plain Name' WHERE id = ?", mcpUser);
            jdbc.update("UPDATE users SET full_name = 'someone@example.test' WHERE id = ?", unapproved.id());
            UUID stranger = UUID.randomUUID();
            var names = JSON.readTree(ai.get("auth", "member-names/" + token + "/" + mcpUser + "/" + shared + "/" + mcpUser + ","
                    + unapproved.id() + "," + stranger));
            assertEquals("Plain Name", names.path(mcpUser.toString()).asText());
            assertTrue(names.path(unapproved.id().toString()).isNull(), "a name like an address was sent");
            assertTrue(names.has(stranger.toString()) && names.path(stranger.toString()).isNull());
            assertEquals("null", ai.get("auth", "member-names/" + token + "/" + mcpUser + "/" + foreign + "/" + unapproved.id()));

            // Another person's token, a token nobody approved, and each way a token ends.
            assertEquals("false", gatewayReads.get("auth", "mcp-token/" + foreignToken + "/" + mcpUser));
            assertEquals("null", ai.get("auth", "mcp-workspaces/" + foreignToken + "/" + mcpUser));
            assertEquals("null", ai.get("auth", "member-names/" + foreignToken + "/" + mcpUser + "/" + shared + "/"
                    + mcpUser));
            assertEquals("false", gatewayReads.get("auth", "mcp-token/" + foreignToken + "/" + unapproved.id()));
            assertEquals("null", ai.get("auth", "mcp-workspaces/" + foreignToken + "/" + unapproved.id()));
            for (String[] change : new String[][] {
                {"UPDATE users SET status = 'PENDING_VERIFICATION' WHERE id = '" + mcpUser + "'",
                    "UPDATE users SET status = 'ACTIVE' WHERE id = '" + mcpUser + "'"},
                {"UPDATE personal_access_tokens SET created_at = now() - interval '2 days', expires_at = now() WHERE id = '"
                        + token + "'", "UPDATE personal_access_tokens SET expires_at = NULL WHERE id = '" + token + "'"},
                {"UPDATE personal_access_tokens SET revoked_at = now() WHERE id = '" + token + "'",
                    "UPDATE personal_access_tokens SET revoked_at = NULL WHERE id = '" + token + "'"}}) {
                jdbc.update(change[0]);
                try {
                    assertEquals("false", gatewayReads.get("auth", live), change[0]);
                    assertEquals("null", ai.get("auth", spaces), change[0]);
                    assertEquals("null", ai.get("auth", "member-names/" + token + "/" + mcpUser + "/" + shared + "/"
                            + mcpUser), change[0]);
                } finally {
                    jdbc.update(change[1]);
                }
            }

            // More than the cap is no answer at all, never a shorter list.
            jdbc.update("""
                    WITH made AS (INSERT INTO workspaces(name, slug, owner_id)
                        SELECT 'Many', 'many-' || gen_random_uuid(), ? FROM generate_series(1, 99) RETURNING id)
                    INSERT INTO workspace_members(workspace_id, user_id, role) SELECT id, ?, 'MEMBER' FROM made
                    """, unapproved.id(), mcpUser);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> ai.get("auth", spaces));
        } finally {
            server.stop(0);
            jdbc.update("DELETE FROM workspace_members WHERE user_id = ? AND role = 'MEMBER'", mcpUser);
        }
    }

    private static final String MCP_CHECK = "/internal/auth/mcp-token";

    private Person mcpPerson() throws Exception {
        clearRateLimits();
        jdbc.update("DELETE FROM personal_access_tokens WHERE user_id = ?", mcpUser);
        return new Person(mcpUser, MCP_EMAIL,
                credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(MCP_EMAIL))).access());
    }

    private static UUID tokenId(String raw) {
        return jdbc.queryForObject("SELECT id FROM personal_access_tokens WHERE token_prefix = ?", UUID.class,
                raw.substring(0, 16));
    }

    private static HttpResponse<String> mcpCheck(String caller, String credential) throws Exception {
        return request(owner, "GET", MCP_CHECK, credential, null,
                signed(caller, "GET", MCP_CHECK, credential, null, Instant.now().plusSeconds(2)));
    }

    private static int accessTokens(Person person, String condition) {
        return count("SELECT count(*) FROM personal_access_tokens WHERE user_id = '" + person.id() + "' AND " + condition);
    }

    private static String accessToken(Person person, String name) throws Exception {
        var created = request(gateway, "POST", AUTH + "/tokens", person.access(), Map.of("name", name));
        assertEquals(201, created.statusCode());
        return JSON.readTree(created.body()).path("token").asText();
    }

    private static int identities(long github) {
        return count("SELECT count(*) FROM user_identities WHERE provider_user_id = '" + github + "'");
    }

    /** A new GitHub account with these verified addresses, the first one primary. */
    private static long githubAccount(String emails) {
        long id = NEXT_GITHUB.incrementAndGet();
        GITHUB_EMAILS.put(id, emails);
        return id;
    }

    private static HttpResponse<String> startWeb(String route, Person person) throws Exception {
        var start = request(gateway, "POST", AUTH + route, person == null ? null : person.access(), null);
        assertEquals(200, start.statusCode());
        return start;
    }

    private static Map<String, String> bindingOf(HttpResponse<String> start) {
        return Map.of("Cookie", cookie(start, "devflow_oauth_binding", "SameSite=Lax", "/api/v1/auth/oauth/github"));
    }

    private static void linkGitHub(Person person, long github) throws Exception {
        var start = startWeb("/oauth/github/link", person);
        assertEquals("https://split.example.test/account?linked=github",
                location(callback(start, github, bindingOf(start))));
    }

    private static Credentials webSignIn(long github) throws Exception {
        var start = startWeb("/oauth/github/authorize", null);
        var done = callback(start, github, bindingOf(start));
        String code = field(URI.create(location(done)).getRawFragment(), "code");
        return credentials(request(gateway, "POST", AUTH + "/oauth/exchange", null, Map.of("code", code),
                Map.of("Cookie", cookie(done, "devflow_oauth_handoff", "SameSite=Strict", "/api/v1/auth/oauth/exchange"))));
    }

    private enum BoardState { UP, FAILING, HANGING }

    private record BoardAuditRow(UUID id, String action, UUID actor, Instant at) {}

    private static String auditSlice(String[] path) {
        // Auth must not even keep a pooled connection while it waits, with or without a transaction on it.
        HELD_CONNECTIONS.addAndGet(pool.getHikariPoolMXBean().getActiveConnections());
        ON_AUDIT_READ.get().run();
        Instant from = instant(path[8]);
        Instant to = instant(path[9]);
        Instant cutoff = instant(path[10]);
        Instant beforeAt = instant(path[11]);
        String beforeId = path[12];
        int limit = Integer.parseInt(path[13]);
        var rows = BOARD_AUDIT.getOrDefault(UUID.fromString(path[5]), List.of()).stream()
                .filter(row -> "-".equals(path[6]) || path[6].equals(String.valueOf(row.actor())))
                .filter(row -> "-".equals(path[7]) || path[7].equals(row.action()))
                .filter(row -> (from == null || !row.at().isBefore(from)) && (to == null || !row.at().isAfter(to)))
                .filter(row -> !row.at().isAfter(cutoff))
                .filter(row -> beforeAt == null || row.at().isBefore(beforeAt)
                        || row.at().equals(beforeAt) && row.id().toString().compareTo(beforeId) < 0)
                .sorted(java.util.Comparator.comparing(BoardAuditRow::at)
                        .thenComparing(row -> row.id().toString()).reversed())
                .limit(limit + 1).toList();
        var items = new ArrayList<Map<String, Object>>();
        for (var row : rows.subList(0, Math.min(limit, rows.size()))) {
            var item = new HashMap<String, Object>();
            item.put("localId", row.id());
            item.put("action", row.action());
            item.put("resourceType", "TASK");
            item.put("resourceId", row.id());
            item.put("actorKind", row.actor() == null ? "SYSTEM_GIT" : "USER");
            item.put("actorId", row.actor());
            item.put("changedFields", List.of("title"));
            item.put("occurredAt", row.at().toString());
            items.add(item);
        }
        try {
            return JSON.writeValueAsString(Map.of("items", items, "hasMore", rows.size() > limit));
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Instant instant(String micros) {
        return "-".equals(micros) ? null : Instant.EPOCH.plus(Long.parseLong(micros), java.time.temporal.ChronoUnit.MICROS);
    }

    private static UUID authAudit(String space, UUID id, UUID actor, String action, Instant at) {
        jdbc.update("""
                INSERT INTO workspace_security_audit_events(id, workspace_id, action, resource_type, resource_id,
                    actor_kind, actor_id, changed_fields, created_at)
                VALUES (?, ?, ?, 'WORKSPACE', ?, 'USER', ?, 'name', ?)
                """, id, UUID.fromString(space), action, UUID.fromString(space), actor, java.sql.Timestamp.from(at));
        return id;
    }

    private static UUID boardAudit(String space, UUID id, UUID actor, String action, Instant at) {
        BOARD_AUDIT.computeIfAbsent(UUID.fromString(space), ignored -> new CopyOnWriteArrayList<>())
                .add(new BoardAuditRow(id, action, actor, at));
        return id;
    }

    private static HttpResponse<String> auditLog(Person person, String space, String query) throws Exception {
        clearLimits();
        return request(gateway, "GET", "/api/v1/audit-logs?workspaceId=" + space + query, person.access(), null);
    }

    private static HttpResponse<String> auditExport(Person person, String space, String query) throws Exception {
        clearLimits();
        return request(gateway, "GET", "/api/v1/audit-logs/export?workspaceId=" + space + query, person.access(), null);
    }

    private static void clearLimits() {
        owner.getBean(RateLimiterService.class).clearAll();
    }

    private static List<String> auditIds(HttpResponse<String> page) throws Exception {
        assertEquals(200, page.statusCode(), page.body());
        return JSON.readTree(page.body()).path("items").findValuesAsText("id");
    }

    private static double unansweredAuditReads() {
        return owner.getBean(io.micrometer.core.instrument.MeterRegistry.class)
                .counter("devflow.auth.audit_source.unavailable").count();
    }

    /** Board's private read port, with the real signature and permission checks. */
    private static String boardRead(String[] path) {
        BOARD_READS.add(path[2] + " " + path[4]);
        recordOpenTransactions();
        if (BOARD_STATE.get() == BoardState.FAILING) {
            throw new IllegalStateException("Board is down");
        }
        if (BOARD_STATE.get() == BoardState.HANGING) {
            try {
                Thread.sleep(4000);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        }
        if ("audit-slice".equals(path[4])) return auditSlice(path);
        return Boolean.toString(UUID.fromString(path[5]).equals(BOARDS.get(UUID.fromString(path[6]))));
    }

    private record Person(UUID id, String email, String access) {
        @Override public String toString() { return "Person[redacted]"; }
    }

    private Person person() throws Exception {
        clearRateLimits();
        String email = newEmail();
        UUID id = activeUser(email, PASSWORD);
        return new Person(id, email, credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(email))).access());
    }

    private static JsonNode createWorkspace(Person person, String name) throws Exception {
        var created = request(gateway, "POST", AUTH + "/workspaces", person.access(), Map.of("name", name));
        assertEquals(201, created.statusCode());
        return JSON.readTree(created.body());
    }

    private static String invitations(String workspaceId) {
        return AUTH + "/workspaces/" + workspaceId + "/invitations";
    }

    private static HttpResponse<String> invite(Person person, String workspaceId, String email, String role)
            throws Exception {
        return request(gateway, "POST", invitations(workspaceId), person.access(),
                role == null ? Map.of("email", email) : Map.of("email", email, "role", role));
    }

    private static HttpResponse<String> revoke(Person person, String workspaceId, String invitation) throws Exception {
        return request(gateway, "DELETE", invitations(workspaceId) + "/" + invitation, person.access(), null);
    }

    private static HttpResponse<String> accept(Person person, String token) throws Exception {
        return request(gateway, "POST", AUTH + "/invitations/accept", person == null ? null : person.access(),
                Map.of("token", token));
    }

    private static HttpResponse<String> preview(String token) throws Exception {
        return request(gateway, "GET", AUTH + "/invitations/preview?token=" + token, null, null);
    }

    private static HttpResponse<String> patchSettings(Person person, String workspaceId, Map<String, String> body)
            throws Exception {
        return request(gateway, "PATCH", "/api/v1/workspaces/" + workspaceId, person.access(), body);
    }

    private static JsonNode settings(Person person, String workspaceId) throws Exception {
        var response = request(gateway, "GET", "/api/v1/workspaces/" + workspaceId + "/settings", person.access(), null);
        assertEquals(200, response.statusCode());
        return JSON.readTree(response.body());
    }

    /** The live decision that Board, GitCI and Notification ask for on every request. */
    private static HttpResponse<String> access(String caller, String workspaceId, Person person) throws Exception {
        String path = "/internal/auth/workspaces/" + workspaceId + "/access";
        return request(owner, "GET", path, person.access(), null, signed(caller, "GET", path, person.access(), null, null));
    }

    private static void refused(HttpResponse<String> response, int status, String code) throws Exception {
        assertEquals(status, response.statusCode());
        assertEquals(code, code(response));
    }

    private static String invitationToken(String email, int mails) throws Exception {
        awaitMail(email, mails);
        return SMTP.to(email).getLast().field("/invitations/accept\\?token=([A-Za-z0-9_-]+)");
    }

    private static String memberPath(String workspaceId, UUID member) {
        return AUTH + "/workspaces/" + workspaceId + "/members/" + member;
    }

    private static HttpResponse<String> role(Person actor, String workspaceId, UUID member, String role)
            throws Exception {
        return request(gateway, "PATCH", memberPath(workspaceId, member) + "/role",
                actor == null ? null : actor.access(), Map.of("role", role));
    }

    private static HttpResponse<String> remove(Person actor, String workspaceId, UUID member) throws Exception {
        return request(gateway, "DELETE", memberPath(workspaceId, member), actor == null ? null : actor.access(), null);
    }

    private static HttpResponse<String> transfer(Person actor, String workspaceId, UUID heir) throws Exception {
        return request(gateway, "POST", AUTH + "/workspaces/" + workspaceId + "/transfer-ownership",
                actor == null ? null : actor.access(), Map.of("newOwnerId", heir.toString()));
    }

    private static CompletableFuture<HttpResponse<String>> sending(String method, String path, Person actor,
            Map<String, String> body) {
        try {
            return HTTP.sendAsync(httpRequest(gateway, method, path, actor.access(), body, Map.of()),
                    HttpResponse.BodyHandlers.ofString());
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static Map<UUID, String> roles(String workspaceId) {
        var roles = new HashMap<UUID, String>();
        jdbc.query("SELECT user_id, role FROM workspace_members WHERE workspace_id = ?",
                row -> { roles.put(row.getObject(1, UUID.class), row.getString(2)); }, UUID.fromString(workspaceId));
        return roles;
    }

    private static void assertOnlyOwner(String workspaceId, Person expected) {
        assertEquals(List.of(expected.id()), roles(workspaceId).entrySet().stream()
                .filter(entry -> "OWNER".equals(entry.getValue())).map(Map.Entry::getKey).toList());
        assertEquals(expected.id(), jdbc.queryForObject("SELECT owner_id FROM workspaces WHERE id = ?", UUID.class,
                UUID.fromString(workspaceId)));
    }

    /** What Board, GitCI and Notification are told on their next request; a null role is a refusal. */
    private static void assertAccess(String workspaceId, Person person, String role) throws Exception {
        for (String caller : List.of("board", "gitci", "notification")) {
            var decision = access(caller, workspaceId, person);
            assertEquals(role == null ? 403 : 200, decision.statusCode(), caller);
            if (role != null) assertEquals(role, JSON.readTree(decision.body()).path("role").asText(), caller);
        }
    }

    private static String currentSession(Person person) throws Exception {
        for (JsonNode row : JSON.readTree(request(gateway, "GET", AUTH + "/me/sessions?limit=20", person.access(), null)
                .body()).path("sessions")) {
            if (row.path("current").asBoolean()) return row.path("sessionId").asText();
        }
        throw new AssertionError("the current session is not listed");
    }

    /** Sends the requests while the workspace row is locked, so that all of them really wait for each other. */
    private static List<Integer> overlapping(String workspaceId,
            java.util.function.Supplier<List<CompletableFuture<HttpResponse<String>>>> requests) throws Exception {
        List<CompletableFuture<HttpResponse<String>>> sent;
        try (var connection = java.sql.DriverManager.getConnection(
                ((DriverManagerDataSource) pool.getDataSource()).getUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                var lock = connection.prepareStatement("SELECT 1 FROM workspaces WHERE id = ? FOR UPDATE")) {
            connection.setAutoCommit(false);
            lock.setObject(1, UUID.fromString(workspaceId));
            lock.executeQuery();
            sent = requests.get();
            int expected = sent.size();
            await(() -> count("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database()"
                    + " AND wait_event_type = 'Lock'") >= expected, "the requests did not wait for the workspace");
            connection.rollback();
        }
        return sent.stream().map(CompletableFuture::join).map(HttpResponse::statusCode).toList();
    }

    private static void join(String workspaceId, Person person, String role) {
        jdbc.update("INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, ?)",
                UUID.fromString(workspaceId), person.id(), role);
    }

    private static int owned(Person person) {
        return count("SELECT count(*) FROM workspaces WHERE owner_id = '" + person.id() + "'");
    }

    private static int members(String workspaceId) {
        return count("SELECT count(*) FROM workspace_members WHERE workspace_id = '" + workspaceId + "'");
    }

    private static List<String> audit(String workspaceId) {
        return jdbc.queryForList("SELECT action FROM workspace_security_audit_events WHERE workspace_id = ? ORDER BY action",
                String.class, UUID.fromString(workspaceId));
    }

    private static String newEmail() {
        return "split-" + UUID.randomUUID() + "@example.test";
    }

    private static String newPassword() {
        return "SplitA9-" + UUID.randomUUID();
    }

    private static Map<String, String> signIn(String email, String password) {
        return Map.of("email", email, "password", password, "turnstileToken", TURNSTILE_TOKEN);
    }

    private static Map<String, String> registration(String email) {
        return signIn(email, NEW_PASSWORD);
    }

    private static HttpResponse<String> register(ServletWebServerApplicationContext server, String email,
            Map<String, String> headers) throws Exception {
        return request(server, "POST", AUTH + "/register", null, registration(email), headers);
    }

    private static HttpResponse<String> resend(String email) throws Exception {
        return request(gateway, "POST", AUTH + "/resend-verification", null, Map.of("email", email));
    }

    private static HttpResponse<String> forgot(String email) throws Exception {
        return request(gateway, "POST", AUTH + "/forgot-password", null,
                Map.of("email", email, "turnstileToken", TURNSTILE_TOKEN));
    }

    private static HttpResponse<String> verifyEmail(String token, String password) throws Exception {
        return request(gateway, "POST", AUTH + "/verify-email", null, Map.of("token", token, "newPassword", password));
    }

    private static HttpResponse<String> resetPassword(String token, String password) throws Exception {
        return request(gateway, "POST", AUTH + "/reset-password", null, Map.of("token", token, "newPassword", password));
    }

    private static String code(HttpResponse<String> problem) throws Exception {
        return JSON.readTree(problem.body()).path("code").asText();
    }

    private static String resetToken(String email, int mails) throws Exception {
        assertEquals(202, forgot(email).statusCode());
        awaitMail(email, mails);
        return SMTP.to(email).getLast().field("/reset-password\\?token=([A-Za-z0-9_-]+)");
    }

    private static String verificationToken(String email, int mails) throws Exception {
        awaitMail(email, mails);
        return SMTP.to(email).getLast().field("/verify-email\\?token=([A-Za-z0-9_-]+)");
    }

    /** The account's last message is the password notice, and no second one follows. */
    private static void assertOneNotice(String email, int mails) throws Exception {
        awaitMail(email, mails);
        Thread.sleep(300);
        // Only the password notice mentions the revoked tokens, in either language.
        assertEquals(1, SMTP.to(email).stream().filter(mail -> mail.text().contains("personal access token")).count());
        assertEquals(mails, SMTP.to(email).size());
    }

    private static void awaitMail(String email, int mails) throws Exception {
        await(() -> SMTP.to(email).size() >= mails, "the message did not arrive");
    }

    /**
     * CapturedOutput stores the text it has read after it has read it, so a line that arrives in between
     * stays invisible until something else is printed. The empty line makes every look a fresh one.
     */
    private static void awaitLog(CapturedOutput output, String text, String failure) throws Exception {
        await(() -> {
            System.out.println();
            return output.getAll().contains(text);
        }, failure);
    }

    private static void await(BooleanSupplier done, String failure) throws Exception {
        Instant end = Instant.now().plusSeconds(15);
        while (!done.getAsBoolean()) {
            assertTrue(Instant.now().isBefore(end), failure);
            Thread.sleep(20);
        }
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static String storeToken(UUID user, String type, String expiresIn, String usedAt) throws Exception {
        String token = newOpaqueCode();
        jdbc.update("INSERT INTO verification_tokens(user_id, token_hash, type, expires_at, used_at)"
                + " VALUES (?, ?, ?, now() + ?::interval, " + usedAt + ")", user, sha256(token), type, expiresIn);
        return token;
    }

    private static int tokenRows(String token) throws Exception {
        return count("SELECT count(*) FROM verification_tokens WHERE token_hash = '" + sha256(token) + "'");
    }

    private static int openTokens(String email, String type) {
        return count("SELECT count(*) FROM verification_tokens t JOIN users u ON u.id = t.user_id WHERE u.email = '"
                + email + "' AND t.type = '" + type + "' AND t.used_at IS NULL");
    }

    private static String passwordHash(UUID user) {
        return jdbc.queryForObject("SELECT password_hash FROM users WHERE id = ?", String.class, user);
    }

    /** Counts outside calls made while a request holds a transaction open. */
    private static void recordOpenTransactions() {
        OPEN_TRANSACTIONS.addAndGet(count("""
                SELECT count(*) FROM pg_stat_activity
                WHERE usename = current_user AND state LIKE 'idle in transaction%'
                """));
    }

    @Test
    void onlyTheOwnerWithTheExactNameDeletesAWorkspace() throws Exception {
        pauseErasure();
        var boss = person();
        var admin = person();
        var member = person();
        var outsider = person();
        String space = createWorkspace(boss, "Precious").path("id").asText();
        join(space, admin, "ADMIN");
        join(space, member, "MEMBER");
        var before = authRows().dump(authRows().tables());

        for (var refused : List.of(admin, member, outsider)) {
            refused(deleteWorkspace(refused, space, "Precious"), 403, "WORKSPACE_PERMISSION_DENIED");
        }
        refused(deleteWorkspace(boss, UUID.randomUUID().toString(), "Precious"), 403, "WORKSPACE_PERMISSION_DENIED");
        refused(deleteWorkspace(boss, space, "precious"), 409, "WORKSPACE_NAME_MISMATCH");
        assertEquals(400, deleteWorkspace(boss, space, " ").statusCode());
        assertEquals(400, request(gateway, "DELETE", "/api/v1/workspaces/" + space, boss.access(), null).statusCode());
        assertEquals(401, request(gateway, "DELETE", "/api/v1/workspaces/" + space, null,
                Map.of("confirmationName", "Precious")).statusCode());

        assertEquals(before, authRows().dump(authRows().tables()), "a refused deletion changed something");
        assertEquals(0, erasureSteps(space));
    }

    @Test
    void accessEndsWithTheDeletionAndTheOtherServicesFollow(CapturedOutput output) throws Exception {
        var boss = person();
        var member = person();
        String space = createWorkspace(boss, "Doomed").path("id").asText();
        String other = createWorkspace(boss, "Kept").path("id").asText();
        for (String joined : List.of(space, other)) {
            join(joined, member, "MEMBER");
            authAudit(joined, UUID.randomUUID(), member.id(), "WORKSPACE_SETTINGS_UPDATED", Instant.now());
        }
        String invited = newEmail();
        assertEquals(201, invite(boss, space, invited, "MEMBER").statusCode());
        assertEquals(201, invite(boss, other, newEmail(), "MEMBER").statusCode());
        String token = invitationToken(invited, 1);
        assertEquals(200, access("board", space, member).statusCode());
        var kept = naming(other);
        int receipts = count("SELECT count(*) FROM workspace_erasure_receipts");

        var deleted = deleteWorkspace(boss, space, "Doomed");

        assertEquals(202, deleted.statusCode());
        assertEquals("", deleted.body());
        for (var person : List.of(boss, member)) {
            for (String service : List.of("board", "gitci", "notification")) {
                assertEquals(403, access(service, space, person).statusCode(), service);
            }
            assertEquals(403, request(gateway, "GET", "/api/v1/workspaces/" + space + "/settings", person.access(), null)
                    .statusCode());
            assertEquals(403, auditLog(person, space, "").statusCode());
            assertFalse(request(gateway, "GET", AUTH + "/workspaces", person.access(), null).body().contains(space));
            assertEquals(200, access("board", other, person).statusCode());
        }
        assertNotEquals(200, preview(token).statusCode());
        assertNotEquals(200, accept(member, token).statusCode());
        assertEquals(java.util.Set.of("split_erasure_jobs"), authRows().naming(UUID.fromString(space)));
        assertEquals(kept, naming(other), "another workspace changed");
        assertEquals(4, erasureSteps(space));
        assertEquals(receipts, count("SELECT count(*) FROM workspace_erasure_receipts"), "a receipt before the end");

        refused(deleteWorkspace(boss, space, "Doomed"), 403, "WORKSPACE_PERMISSION_DENIED");
        assertEquals(4, erasureSteps(space));
        assertFalse(output.getAll().contains("Doomed"), "the name of the workspace is in the log");
    }

    @Test
    void ofTwoDeletionsAtOnceOneIsAccepted() throws Exception {
        var boss = person();
        String space = createWorkspace(boss, "Twice").path("id").asText();

        var statuses = overlapping(space, () -> List.of(
                sending("DELETE", "/api/v1/workspaces/" + space, boss, Map.of("confirmationName", "Twice")),
                sending("DELETE", "/api/v1/workspaces/" + space, boss, Map.of("confirmationName", "Twice"))));

        assertEquals(List.of(202, 403), statuses.stream().sorted().toList());
        assertEquals(4, erasureSteps(space));
    }

    /** Without the job nothing would tell the other services, so the workspace has to stay. */
    @Test
    void withoutItsJobAWorkspaceStays() throws Exception {
        var boss = person();
        String space = createWorkspace(boss, "Stays").path("id").asText();
        var before = naming(space);
        withoutErasureSteps(() -> assertEquals(503, deleteWorkspace(boss, space, "Stays").statusCode()));
        assertEquals(before, naming(space));
        assertEquals(200, access("board", space, boss).statusCode());
        assertEquals(202, deleteWorkspace(boss, space, "Stays").statusCode());
    }

    @Test
    void aRefusedAccountDeletionChangesNothing() throws Exception {
        var boss = person();
        var member = person();
        String shared = createWorkspace(boss, "Shared").path("id").asText();
        createWorkspace(boss, "Alone");
        join(shared, member, "ADMIN");
        var before = naming(boss.id().toString());

        refused(deleteAccount(boss, Map.of("password", "not-the-password")), 403, "REAUTHENTICATION_FAILED");
        refused(deleteAccount(boss, Map.of("reauthToken", newOpaqueCode())), 403, "REAUTHENTICATION_FAILED");
        assertEquals(400, deleteAccount(boss, Map.of()).statusCode());
        var blocked = deleteAccount(boss, Map.of("password", PASSWORD));
        refused(blocked, 409, "WORKSPACE_OWNERSHIP_TRANSFER_REQUIRED");
        assertEquals(List.of(shared), JSON.readTree(blocked.body()).path("workspaces").findValuesAsText("id"));
        assertEquals(401, request(gateway, "DELETE", AUTH + "/me", null, Map.of("password", PASSWORD)).statusCode());

        assertEquals(before, naming(boss.id().toString()), "a refused deletion changed something");
        assertEquals(0, erasureSteps(boss.id().toString()));
        assertEquals(200, request(gateway, "GET", AUTH + "/me", boss.access(), null).statusCode());
    }

    /** The account has a row in every table of Auth, also in those that a later migration adds. */
    @Test
    void aDeletedAccountLosesEveryAccessAndLeavesNoRow(CapturedOutput output) throws Exception {
        String email = newEmail();
        UUID filled = UUID.randomUUID();
        fillEveryTable(LEAVER, filled, email);
        jdbc.update("DELETE FROM auth_mfa_factors WHERE user_id = ?", LEAVER);
        clearLimits();
        var session = credentials(request(gateway, "POST", AUTH + "/login", null, loginBody(email)));
        var leaver = new Person(LEAVER, email, session.access());
        String second = createWorkspace(leaver, "Alone").path("id").asText();
        String token = accessToken(leaver, "mcp");
        var other = person();
        String kept = createWorkspace(other, "Kept").path("id").asText();
        join(kept, leaver, "ADMIN");
        authAudit(kept, UUID.randomUUID(), LEAVER, "WORKSPACE_SETTINGS_UPDATED", Instant.now());
        UUID stranger = UUID.randomUUID();
        fillEveryTable(stranger, UUID.randomUUID(), newEmail());
        assertEquals(200, mcpCheck("gateway", token).statusCode());
        assertEquals(200, access("board", kept, leaver).statusCode());
        var strangerRows = naming(stranger.toString());
        var otherRows = naming(other.id().toString());

        var deleted = deleteAccount(leaver, Map.of("password", PASSWORD));

        assertEquals(202, deleted.statusCode());
        assertEquals("", deleted.body());
        assertEquals(401, request(gateway, "GET", AUTH + "/me", session.access(), null).statusCode());
        assertEquals(401, internalSession(session.access()).statusCode(), "sockets ask this");
        assertEquals(401, request(gateway, "POST", AUTH + "/refresh", null, Map.of("refreshToken", session.refresh()))
                .statusCode());
        assertEquals(401, mcpCheck("gateway", token).statusCode());
        assertEquals(401, request(gateway, "POST", AUTH + "/login", null, loginBody(email)).statusCode());
        assertNotEquals(200, access("board", kept, leaver).statusCode());
        assertEquals(java.util.Set.of("account_deletion_audit", "split_erasure_jobs"), authRows().naming(LEAVER));
        assertEquals(List.of(), naming(email), "the address is still there");
        assertEquals(3, erasureSteps(LEAVER.toString()));
        for (String alone : List.of(second, filled.toString())) {
            assertEquals(java.util.Set.of("split_erasure_jobs"), authRows().naming(UUID.fromString(alone)));
            assertEquals(4, erasureSteps(alone));
        }
        assertEquals(strangerRows, naming(stranger.toString()), "another account changed");
        assertEquals(otherRows, naming(other.id().toString()), "another account changed");
        assertEquals(0, erasureSteps(kept));

        // The same address starts again as somebody else.
        clearLimits();
        assertEquals(201, register(gateway, email, Map.of()).statusCode());
        assertEquals(200, verifyEmail(verificationToken(email, 1), NEW_PASSWORD).statusCode());
        clearLimits();
        var again = credentials(request(gateway, "POST", AUTH + "/login", null, signIn(email, NEW_PASSWORD)));
        var me = JSON.readTree(request(gateway, "GET", AUTH + "/me", again.access(), null).body());
        assertNotEquals(LEAVER.toString(), me.path("id").asText());
        assertEquals(0, JSON.readTree(request(gateway, "GET", AUTH + "/workspaces", again.access(), null).body()).size());
        assertEquals(401, internalSession(session.access()).statusCode());
        assertFalse(output.getAll().contains(email), "the address is in the log");
    }

    @Test
    void anAccountWithoutAPasswordIsDeletedWithAFreshGitHubProof() throws Exception {
        long github = githubAccount("leaves-" + newEmail());
        var session = webSignIn(github);
        UUID id = jdbc.queryForObject("SELECT user_id FROM user_identities WHERE provider_user_id = ?", UUID.class,
                Long.toString(github));
        var person = new Person(id, GITHUB_EMAILS.get(github), session.access());
        var start = startWeb("/oauth/github/reauth", person);
        String proof = field(URI.create(location(callback(start, github, bindingOf(start)))).getRawFragment(), "reauth");

        refused(deleteAccount(person(), Map.of("reauthToken", proof)), 403, "REAUTHENTICATION_FAILED");
        assertEquals(202, deleteAccount(person, Map.of("reauthToken", proof)).statusCode());

        assertEquals(0, identities(github));
        assertEquals(3, erasureSteps(id.toString()));
    }

    @Test
    void withoutItsJobAnAccountStays() throws Exception {
        var person = person();
        var before = naming(person.id().toString());
        withoutErasureSteps(() -> assertTrue(deleteAccount(person, Map.of("password", PASSWORD)).statusCode() >= 500));
        assertEquals(before, naming(person.id().toString()));
        assertEquals(200, request(gateway, "GET", AUTH + "/me", person.access(), null).statusCode());
    }

    private static HttpResponse<String> deleteAccount(Person person, Map<String, String> credential) throws Exception {
        clearLimits();
        return request(gateway, "DELETE", AUTH + "/me", person.access(), credential);
    }

    /** Creates an account with a workspace and with a row in every other table. */
    private static void fillEveryTable(UUID user, UUID space, String email) {
        String hash = "repeat(md5(random()::text), 2)";
        new SchemaRows(jdbc, Map.ofEntries(
                Map.entry("users.id", ":user"), Map.entry("users.email", "'" + email + "'"),
                Map.entry("users.password_hash", "'" + new BCryptPasswordEncoder(4).encode(PASSWORD) + "'"),
                Map.entry("users.status", "'ACTIVE'"), Map.entry("users.email_verified_at", "now()"),
                Map.entry("workspaces.id", ":workspace"),
                Map.entry("workspace_invitations.email", "'" + email + "'"),
                Map.entry("auth_mfa_challenges.challenge_hash", hash),
                Map.entry("auth_mfa_recovery_codes.code_hash", hash),
                Map.entry("auth_mfa_enrollments.encrypted_seed", "'\\x01'"),
                Map.entry("auth_mfa_factors.encrypted_seed", "'\\x01'"),
                Map.entry("personal_access_tokens.token_prefix", "'dfp_' || left(md5(random()::text), 12)"),
                Map.entry("oauth_flows.intent", "'LINK'"), Map.entry("oauth_flows.family_id", "null"),
                Map.entry("verification_tokens.type", "'OAUTH_HANDOFF'"),
                Map.entry("verification_tokens.family_id", "null"),
                Map.entry("split_erasure_steps.lease", "null")), java.util.Set.of()).fill(space, user);
        // Only a deletion writes these.
        jdbc.update("DELETE FROM account_deletion_audit WHERE user_id = ?", user);
        jdbc.update("DELETE FROM split_erasure_jobs WHERE subject_id IN (?, ?)", user, space);
    }

    private static HttpResponse<String> deleteWorkspace(Person person, String space, String name) throws Exception {
        clearLimits();
        return request(gateway, "DELETE", "/api/v1/workspaces/" + space, person.access(), Map.of("confirmationName", name));
    }

    private static void withoutErasureSteps(org.junit.jupiter.api.function.Executable refused) throws Exception {
        try (var admin = java.sql.DriverManager.getConnection(
                ((DriverManagerDataSource) pool.getDataSource()).getUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                var statement = admin.createStatement()) {
            statement.execute("REVOKE INSERT ON split_erasure_steps FROM auth_runtime");
            try {
                refused.execute();
            } catch (Throwable failure) {
                throw new AssertionError(failure);
            } finally {
                statement.execute("GRANT INSERT ON split_erasure_steps TO auth_runtime");
            }
        }
    }

    private static int erasureSteps(String subject) {
        return count("SELECT count(*) FROM split_erasure_steps s JOIN split_erasure_jobs j ON j.id = s.job_id"
                + " WHERE j.subject_id = '" + subject + "'");
    }

    private static SchemaRows authRows() {
        return new SchemaRows(jdbc, Map.of(), java.util.Set.of());
    }

    /** Every row of Auth that names the ID. */
    private static List<String> naming(String id) {
        return authRows().dump(authRows().tables()).values().stream().flatMap(List::stream)
                .filter(row -> row.contains(id)).sorted().toList();
    }

    @Test
    void ownerDeniesClosedRoutesAndUnsignedOrForgedGatewayCalls() throws Exception {
        // A correct signature and a live session, so only the closed route itself can refuse the call.
        String access = login().access();
        clearRateLimits();
        Map<String, String> empty = Map.of();
        for (String route : List.of("GET " + AUTH + "/health")) {
            String method = route.substring(0, route.indexOf(' '));
            String path = route.substring(route.indexOf(' ') + 1);
            var http = request(owner, method, path, access, empty,
                    signed("gateway", method, path, access, empty, Instant.now().plusSeconds(5)));
            assertEquals(403, http.statusCode(), "owner accepted " + route);
            assertEquals("ROUTE_CLOSED", JSON.readTree(http.body()).path("code").asText(), route);
            assertTrue(http.headers().firstValue("Content-Type").orElse("").contains("application/problem+json"));
        }
        for (Class<?> disabled : List.of(io.devflow.board.api.BoardApi.class, StompSessionCloser.class,
                PersonalAccessTokenAuthenticationFilter.class)) {
            assertTrue(owner.getBeansOfType(disabled).isEmpty(), "started closed component " + disabled.getSimpleName());
        }
        int before = count("SELECT count(*) FROM auth_session_families");
        assertEquals(403, request(owner, "POST", AUTH + "/login", null, loginBody(EMAIL)).statusCode());
        assertEquals(403, request(owner, "POST", AUTH + "/login", null, loginBody(EMAIL), Map.of(
                "X-Split-Caller", "gateway", "X-Split-Ts", Long.toString(Instant.now().getEpochSecond()), "X-Split-Sig", "A".repeat(43),
                "X-Split-Deadline", Instant.now().plusSeconds(5).toString(), "X-Split-Client-Ip", "127.0.0.1"))
                .statusCode());
        var expired = request(owner, "POST", AUTH + "/login", null, loginBody(EMAIL),
                signed("gateway", "POST", AUTH + "/login", null, loginBody(EMAIL), Instant.now().minusSeconds(1)));
        assertEquals(503, expired.statusCode());
        assertEquals(before, count("SELECT count(*) FROM auth_session_families"));
        assertEquals(403, request(gateway, "POST", AUTH + "/login", null, loginBody(EMAIL),
                Map.of("X-Split-Client-Ip", "198.51.100.40")).statusCode());
        assertEquals(200, request(gateway, "POST", AUTH + "/login", null, loginBody(EMAIL),
                Map.of("X-Forwarded-For", "198.51.100.40", "Forwarded", "for=198.51.100.41")).statusCode());
        assertTrue(List.of("127.0.0.1", "0:0:0:0:0:0:0:1").contains(VERIFIED_ADDRESS.get()),
                "Turnstile did not receive the gateway-derived client address");
        for (int i = 1; i <= 4; i++) {
            assertEquals(200, request(gateway, "POST", AUTH + "/login", null, loginBody(EMAIL),
                    Map.of("X-Forwarded-For", "198.51.100." + i)).statusCode());
        }
        var limited = request(gateway, "POST", AUTH + "/login", null, loginBody(EMAIL),
                Map.of("X-Forwarded-For", "198.51.100.45"));
        assertEquals(429, limited.statusCode());
        assertEquals("RATE_LIMIT_EXCEEDED", JSON.readTree(limited.body()).path("code").asText());
        assertTrue(limited.headers().firstValue("Retry-After").isPresent());
    }

    @Test
    @Order(Integer.MAX_VALUE)
    void redisOutageFailsClosedBeforeLoginOrProtectedReads() throws Exception {
        var session = login();
        int before = count("SELECT count(*) FROM auth_session_families");
        String reset = resetToken(EMAIL, 1);
        int users = count("SELECT count(*) FROM users");
        int tokens = count("SELECT count(*) FROM verification_tokens WHERE used_at IS NULL");
        REDIS.stop();
        for (String route : RECOVERY_ROUTES) {
            var body = new HashMap<>(registration(newEmail()));
            body.put("token", reset);
            body.put("newPassword", NEW_PASSWORD);
            assertEquals(503, request(gateway, "POST", AUTH + route, null, body).statusCode(), route);
        }
        String space = "/workspaces/" + workspace;
        for (String route : List.of("POST " + AUTH + "/workspaces", "PATCH /api/v1" + space,
                "POST " + AUTH + space + "/invitations", "GET " + AUTH + space + "/invitations",
                "DELETE " + AUTH + space + "/invitations/" + UUID.randomUUID(),
                "GET " + AUTH + "/invitations/preview?token=" + newOpaqueCode(),
                "POST " + AUTH + "/invitations/accept", "POST " + AUTH + "/tokens", "GET " + AUTH + "/tokens",
                "DELETE " + AUTH + "/tokens/" + UUID.randomUUID(), "POST " + AUTH + "/oauth/github/link",
                "DELETE " + AUTH + "/identities/github")) {
            String[] call = route.split(" ");
            assertEquals(503, request(gateway, call[0], call[1], session.access(), "GET".equals(call[0]) ? null
                    : Map.of("name", "Lost", "email", newEmail(), "token", newOpaqueCode())).statusCode(), route);
        }
        assertEquals(0, count("SELECT count(*) FROM workspaces WHERE name = 'Lost'"));
        assertEquals(0, count("SELECT count(*) FROM personal_access_tokens WHERE name = 'Lost'"));
        assertEquals(users, count("SELECT count(*) FROM users"));
        assertEquals(tokens, count("SELECT count(*) FROM verification_tokens WHERE used_at IS NULL"));
        assertEquals(503, request(gateway, "POST", AUTH + "/login", null, loginBody(EMAIL)).statusCode());
        assertEquals(503, request(gateway, "GET", AUTH + "/me", session.access(), null).statusCode());
        assertEquals(503, internalSession(session.access()).statusCode());
        assertEquals(503, mcpCheck("gateway", "dfp_" + "a".repeat(55)).statusCode());
        assertEquals("AUTH_INVALID_TOKEN", refusal(forged(session.access())), "a forged token reached Redis");
        assertEquals(401, internalSession(forged(session.access())).statusCode(), "a forged token reached Redis");
        assertEquals(before, count("SELECT count(*) FROM auth_session_families"));
    }

    private static HttpResponse<String> internalSession(String credential) throws Exception {
        String path = "/internal/auth/session";
        return request(owner, "GET", path, credential, null,
                signed("board", "GET", path, credential, null, null));
    }

    private static Map<String, String> signed(String caller, String method, String path, String access,
            Map<String, String> body, Instant deadline) throws Exception {
        var headers = new HashMap<String, List<String>>();
        if (access != null) headers.put("Authorization", List.of("Bearer " + access));
        if (body != null) headers.put("Content-Type", List.of("application/json"));
        return RequestSignature.sign(gatewayKey, caller, method, path, deadline, deadline == null ? null : "127.0.0.1",
                name -> headers.getOrDefault(name, List.of()),
                body == null ? new byte[0] : JSON.writeValueAsBytes(body));
    }

    private static Credentials login() throws Exception {
        return credentials(request(gateway, "POST", AUTH + "/login", null,
                loginBody(EMAIL)));
    }

    private static Credentials credentials(HttpResponse<String> response) throws Exception {
        assertEquals(200, response.statusCode());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""));
        JsonNode body = JSON.readTree(response.body());
        String access = body.path("accessToken").asText();
        String refresh = body.path("refreshToken").asText();
        assertTrue(!access.isBlank() && !refresh.isBlank(), "missing tokens");
        return new Credentials(access, refresh);
    }

    private record Credentials(String access, String refresh) {
        @Override public String toString() { return "Credentials[redacted]"; }
    }

    private static ServletWebServerApplicationContext start(String service, String... args) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", service, "server.port", 0, "management.server.port", 0,
                "spring.main.banner-mode", "off"));
        app.addInitializers(ctx -> {
            var registry = ctx.getBeanFactory();
            registry.registerSingleton("ready", (BooleanSupplier) () -> true);
            registry.registerSingleton("onShutdown", (Runnable) () -> {});
            registry.registerSingleton("splitMeters", new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            if (service.equals("auth")) {
                // Real DNS has no answer for test domains.
                registry.addBeanPostProcessor(new BeanPostProcessor() {
                    @Override
                    public Object postProcessAfterInitialization(Object bean, String name) {
                        return !(bean instanceof MxLookup) ? bean : (MxLookup) domain -> {
                            recordOpenTransactions();
                            return NO_MX_DOMAIN.equals(domain) ? MxLookup.Result.NO_MX : MxLookup.Result.HAS_MX;
                        };
                    }
                });
                AuthApplication.registerRest(pool, registry);
                registry.registerSingleton("membershipReads", new AuthMembershipReads(pool));
            }
        });
        return (ServletWebServerApplicationContext) app.run(args);
    }

    private static UUID activeUser(String email, String password) {
        return jdbc.queryForObject("""
                INSERT INTO users(email, full_name, password_hash, status, email_verified_at)
                VALUES (?, 'Split Auth Test', ?, 'ACTIVE', now()) RETURNING id
                """, UUID.class, email, password == null ? null : new BCryptPasswordEncoder(4).encode(password));
    }

    private static int count(String query) {
        return jdbc.queryForObject(query, Integer.class);
    }

    private static Map<String, String> loginBody(String email) {
        return Map.of("email", email, "password", PASSWORD, "turnstileToken", TURNSTILE_TOKEN);
    }

    private static String loginChallenge() throws Exception {
        var response = request(gateway, "POST", AUTH + "/login", null, loginBody(MFA_EMAIL));
        assertEquals(202, response.statusCode());
        var body = JSON.readTree(response.body());
        assertTrue(body.path("accessToken").isMissingNode());
        String challenge = body.path("challenge").asText();
        assertFalse(challenge.isBlank(), "MFA challenge missing");
        return challenge;
    }

    private static HttpResponse<String> verifyMfa(String challenge, String recovery) throws Exception {
        return request(gateway, "POST", AUTH + "/mfa/challenge/verify", null,
                Map.of("challenge", challenge, "factor", "RECOVERY_CODE", "code", recovery));
    }

    private static String totp(String key, Instant time) throws Exception {
        byte[] seed = new byte[key.length() * 5 / 8];
        int bits = 0;
        int buffer = 0;
        int position = 0;
        for (char character : key.toCharArray()) {
            int digit = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(character);
            if (digit < 0) throw new IllegalArgumentException("Invalid MFA test seed character");
            buffer = (buffer << 5) | digit;
            bits += 5;
            if (bits >= 8) {
                bits -= 8;
                seed[position++] = (byte) (buffer >> bits);
            }
        }
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(seed, "HmacSHA1"));
        byte[] hash = mac.doFinal(ByteBuffer.allocate(Long.BYTES).putLong(time.getEpochSecond() / 30).array());
        int offset = hash[hash.length - 1] & 0x0f;
        int code = ByteBuffer.wrap(hash, offset, Integer.BYTES).getInt() & Integer.MAX_VALUE;
        return String.format(Locale.ROOT, "%06d", code % 1_000_000);
    }

    private static String newOpaqueCode() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String newVerifier() {
        return UUID.randomUUID().toString() + UUID.randomUUID();
    }

    private static String s256(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Map<String, String> proof(String code, String verifier) {
        return Map.of("code", code, "codeVerifier", verifier);
    }

    private static HttpResponse<String> mobileStart(String intent, String verifier, String access) throws Exception {
        String clientState = "app-state-" + UUID.randomUUID();
        var response = request(gateway, "POST", AUTH + "/oauth/mobile/authorize", access, Map.of(
                "intent", intent, "codeChallengeMethod", "S256", "codeChallenge", s256(verifier),
                "redirectUri", MOBILE_REDIRECT, "state", clientState));
        assertEquals(200, response.statusCode());
        CLIENT_STATES.put(authorization(response, "state"), clientState);
        assertTrue(response.headers().allValues("Set-Cookie").isEmpty());
        return response;
    }

    private static HttpResponse<String> callback(HttpResponse<String> start, long githubId,
            Map<String, String> headers) throws Exception {
        String state = authorization(start, "state");
        String providerCode = providerCode(start, githubId);
        var answer = request(gateway, "GET", AUTH + "/oauth/github/callback?state=" + state + "&code=" + providerCode,
                null, null, headers);
        assertEquals(302, answer.statusCode());
        assertEquals("no-store", answer.headers().firstValue("Cache-Control").orElse(""));
        if (CLIENT_STATES.containsKey(state)) {
            assertEquals(CLIENT_STATES.get(state), field(URI.create(location(answer)).getRawQuery(), "state"));
        }
        return answer;
    }

    private static String providerCode(HttpResponse<String> start, long githubId) throws Exception {
        String providerCode = UUID.randomUUID().toString();
        assertEquals("S256", authorization(start, "code_challenge_method"));
        GITHUB_CHALLENGES.put(providerCode, authorization(start, "code_challenge"));
        GITHUB_CODES.put(providerCode, githubId);
        return providerCode;
    }

    private static String authorization(HttpResponse<String> start, String name) throws Exception {
        return field(URI.create(JSON.readTree(start.body()).path("authorizationUrl").asText()).getRawQuery(), name);
    }

    private static String location(HttpResponse<String> response) {
        return response.headers().firstValue("Location").orElseThrow();
    }

    private static String mobileCode(HttpResponse<String> response) {
        String redirect = location(response);
        assertTrue(redirect.startsWith(MOBILE_REDIRECT + "?"), "invalid mobile callback");
        return field(URI.create(redirect).getRawQuery(), "code");
    }

    private static String cookie(HttpResponse<String> response, String name, String sameSite, String path) {
        String cookie = response.headers().allValues("Set-Cookie").stream()
                .filter(h -> h.startsWith(name + "=")).findFirst().orElse("");
        assertTrue(cookie.contains("HttpOnly") && cookie.contains("Secure")
                && cookie.contains(sameSite) && cookie.contains("Path=" + path), "missing OAuth cookie attributes");
        return cookie.split(";", 2)[0];
    }

    private static String field(String form, String name) {
        if (form != null) {
            for (String pair : form.split("&")) {
                String[] parts = pair.split("=", 2);
                if (parts.length == 2 && name.equals(parts[0])) {
                    return URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
                }
            }
        }
        return "";
    }

    private static void startProvider() throws IOException {
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        provider.createContext("/token", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Long identity = GITHUB_CODES.remove(field(body, "code"));
            String challenge = GITHUB_CHALLENGES.remove(field(body, "code"));
            if (identity == null || challenge == null || !challenge.equals(s256(field(body, "code_verifier")))) {
                json(exchange, Map.of("error", "bad_verification_code"));
                return;
            }
            String token = UUID.randomUUID().toString();
            GITHUB_TOKENS.put("Bearer " + token, identity);
            json(exchange, Map.of("access_token", token));
        });
        provider.createContext("/user", exchange -> {
            Long identity = GITHUB_TOKENS.get(exchange.getRequestHeaders().getFirst("Authorization"));
            json(exchange, identity == null ? Map.of() : Map.of("id", identity, "login", "split-user"));
        });
        provider.createContext("/user/emails", exchange -> {
            Long identity = GITHUB_TOKENS.remove(exchange.getRequestHeaders().getFirst("Authorization"));
            recordOpenTransactions();
            String[] emails = identity == null ? new String[0]
                    : GITHUB_EMAILS.getOrDefault(identity, "github-" + identity + "@example.test").split(",");
            json(exchange, java.util.Arrays.stream(emails).map(email -> Map.of("email", email,
                    "primary", email.equals(emails[0]), "verified", !GITHUB_UNVERIFIED.contains(identity))).toList());
        });
        provider.createContext("/siteverify", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            VERIFIED_ADDRESS.set(field(body, "remoteip"));
            recordOpenTransactions();
            if (SITEVERIFY_DOWN.get()) {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
                return;
            }
            json(exchange, Map.of("success", TURNSTILE_TOKEN.equals(field(body, "response")),
                    "hostname", "split.example.test"));
        });
        provider.start();
    }

    private static void json(HttpExchange exchange, Object response) throws IOException {
        try (exchange) {
            byte[] bytes = JSON.writeValueAsBytes(response);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static String base(ServletWebServerApplicationContext context) {
        return "http://127.0.0.1:" + context.getWebServer().getPort();
    }

    private static HttpResponse<String> request(ServletWebServerApplicationContext server, String method,
            String path, String access, Map<String, String> body) throws Exception {
        return request(server, method, path, access, body, Map.of());
    }

    private static HttpResponse<String> request(ServletWebServerApplicationContext server, String method,
            String path, String access, Map<String, String> body, Map<String, String> headers) throws Exception {
        return HTTP.send(httpRequest(server, method, path, access, body, headers), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpRequest httpRequest(ServletWebServerApplicationContext server, String method,
            String path, String access, Map<String, String> body, Map<String, String> headers) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base(server) + path)).timeout(Duration.ofSeconds(12));
        headers.forEach(request::header);
        if (access != null) request.header("Authorization", "Bearer " + access);
        if (body != null) request.header("Content-Type", "application/json");
        return request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build();
    }
}
