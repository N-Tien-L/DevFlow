package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.devflow.auth.internal.AccountDeletionService;
import io.devflow.auth.internal.PasswordResetService;
import io.devflow.auth.internal.RegistrationService;
import io.devflow.auth.internal.WorkspaceInvitationService;
import io.devflow.auth.internal.passwordreset.PasswordResetEmailSender;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.auth.internal.security.StompSessionCloser;
import io.devflow.auth.internal.verification.VerificationCleanupJob;
import io.devflow.auth.internal.workspace.WorkspaceErasureReceiptCleanupJob;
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
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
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
    private static final ObjectMapper JSON = new ObjectMapper();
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
    private static final Map<String, String> CLIENT_STATES = new ConcurrentHashMap<>();
    private static final AtomicReference<String> VERIFIED_ADDRESS = new AtomicReference<>();

    @TempDir static Path temp;
    private static HikariDataSource pool;
    private static JdbcTemplate jdbc;
    private static HttpServer provider;
    private static byte[] gatewayKey;
    private static UUID workspace;
    private static ServletWebServerApplicationContext owner;
    private static ServletWebServerApplicationContext gateway;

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

        startProvider();
        String providerUrl = "http://127.0.0.1:" + provider.getAddress().getPort();
        gatewayKey = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
        Path keyFile = Files.write(temp.resolve("internal.key"), gatewayKey);
        var keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Path privateKey = Files.write(temp.resolve("auth-private.der"), keyPair.getPrivate().getEncoded());
        Path publicKey = Files.write(temp.resolve("auth-public.der"), keyPair.getPublic().getEncoded());
        byte[] mfa = new byte[32];
        new SecureRandom().nextBytes(mfa);
        owner = start("auth",
                "--DEVFLOW_SPLIT_JWT_KEY_ID=integration-test",
                "--DEVFLOW_SPLIT_JWT_PRIVATE_KEY_FILE=" + privateKey,
                "--DEVFLOW_SPLIT_JWT_PUBLIC_KEY_FILE=" + publicKey,
                "--REDIS_HOST=" + REDIS.getHost(), "--REDIS_PORT=" + REDIS.getMappedPort(6379),
                "--devflow.split.internal-secret-file=" + keyFile,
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
                "--devflow.jwt.refresh-reuse-grace=PT0S");
        gateway = start("", "--devflow.split.internal-secret-file=" + keyFile,
                "--devflow.split.auth-url=" + base(owner));
    }

    @AfterAll
    static void stopSplitHttp() {
        if (gateway != null) gateway.close();
        if (owner != null) owner.close();
        if (pool != null) pool.close();
        if (provider != null) provider.stop(0);
        REDIS.stop();
        POSTGRES.stop();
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
    void callbackDoesNotApplyAnOutstandingWebLink() throws Exception {
        String state = newOpaqueCode();
        String binding = newOpaqueCode();
        String legacyCode = UUID.randomUUID().toString();
        long newIdentity = 9083424;
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(state.getBytes(StandardCharsets.US_ASCII)));
        String bindingDigest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(binding.getBytes(StandardCharsets.US_ASCII)));
        jdbc.update("""
                INSERT INTO oauth_flows(state_hash, binding_hash, intent, user_id, code_verifier, expires_at)
                SELECT ?, ?, 'LINK', id, ?, now() + interval '5 minutes' FROM users WHERE email = ?
                """, digest, bindingDigest, newOpaqueCode(), EMAIL);
        GITHUB_CODES.put(legacyCode, newIdentity);
        try {
            var callback = request(gateway, "GET",
                    AUTH + "/oauth/github/callback?state=" + state + "&code=" + legacyCode, null, null,
                    Map.of("Cookie", "devflow_oauth_binding=" + binding));
            assertEquals(302, callback.statusCode());
            assertEquals("OAUTH_STATE_INVALID", field(URI.create(location(callback)).getRawQuery(), "error"));
            assertTrue(GITHUB_CODES.containsKey(legacyCode), "closed legacy flow contacted the provider");
            assertEquals(0, count("SELECT count(*) FROM user_identities WHERE provider_user_id='9083424'"));
        } finally {
            GITHUB_CODES.remove(legacyCode);
        }
    }

    @Test
    void unboundGitHubIdentityDoesNotProvisionAnAccountOrIssueASession() throws Exception {
        int users = count("SELECT count(*) FROM users");
        int sessions = count("SELECT count(*) FROM auth_session_families");
        var web = request(gateway, "POST", AUTH + "/oauth/github/authorize", null, null);
        String binding = cookie(web, "devflow_oauth_binding", "SameSite=Lax", "/api/v1/auth/oauth/github");
        assertEquals("GITHUB_ACCOUNT_LINK_REQUIRED", field(URI.create(location(
                callback(web, 9083423, Map.of("Cookie", binding)))).getRawQuery(), "error"));
        var mobile = callback(mobileStart("LOGIN", newVerifier(), null), 9083423, Map.of());
        assertEquals("GITHUB_ACCOUNT_LINK_REQUIRED", field(URI.create(location(mobile)).getRawQuery(), "error"));
        assertEquals(users, count("SELECT count(*) FROM users"));
        assertEquals(sessions, count("SELECT count(*) FROM auth_session_families"));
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

    @Test
    void ownerDeniesClosedRoutesAndUnsignedOrForgedGatewayCalls() throws Exception {
        // A correct signature and a live session, so only the closed route itself can refuse the call.
        String access = login().access();
        clearRateLimits();
        Map<String, String> empty = Map.of();
        for (String route : List.of("POST /register", "POST /forgot-password", "POST /reset-password", "POST /tokens",
                "POST /oauth/github/link", "DELETE /identities/github",
                "POST /workspaces/" + workspace + "/invitations")) {
            String method = route.substring(0, route.indexOf(' '));
            String path = AUTH + route.substring(route.indexOf(' ') + 1);
            var http = request(owner, method, path, access, empty,
                    signed("gateway", method, path, access, empty, Instant.now().plusSeconds(5)));
            assertEquals(403, http.statusCode(), "owner accepted " + route);
            assertEquals("ROUTE_CLOSED", JSON.readTree(http.body()).path("code").asText(), route);
            assertTrue(http.headers().firstValue("Content-Type").orElse("").contains("application/problem+json"));
        }
        for (Class<?> disabled : List.of(RegistrationService.class, WorkspaceInvitationService.class,
                AccountDeletionService.class, PasswordResetService.class, VerificationCleanupJob.class,
                WorkspaceErasureReceiptCleanupJob.class, PasswordResetEmailSender.class, StompSessionCloser.class,
                Class.forName("io.devflow.auth.internal.GitHubIdentityMutationController"))) {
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
        REDIS.stop();
        assertEquals(503, request(gateway, "POST", AUTH + "/login", null, loginBody(EMAIL)).statusCode());
        assertEquals(503, request(gateway, "GET", AUTH + "/me", session.access(), null).statusCode());
        assertEquals(503, internalSession(session.access()).statusCode());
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
        String providerCode = UUID.randomUUID().toString();
        assertEquals("S256", authorization(start, "code_challenge_method"));
        GITHUB_CHALLENGES.put(providerCode, authorization(start, "code_challenge"));
        GITHUB_CODES.put(providerCode, githubId);
        var answer = request(gateway, "GET", AUTH + "/oauth/github/callback?state=" + state + "&code=" + providerCode,
                null, null, headers);
        assertEquals(302, answer.statusCode());
        assertEquals("no-store", answer.headers().firstValue("Cache-Control").orElse(""));
        if (CLIENT_STATES.containsKey(state)) {
            assertEquals(CLIENT_STATES.get(state), field(URI.create(location(answer)).getRawQuery(), "state"));
        }
        return answer;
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
            json(exchange, identity == null ? List.of() : List.of(Map.of(
                    "email", GITHUB_EMAILS.getOrDefault(identity, "github-" + identity + "@example.test"),
                    "primary", true, "verified", true)));
        });
        provider.createContext("/siteverify", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            VERIFIED_ADDRESS.set(field(body, "remoteip"));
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
