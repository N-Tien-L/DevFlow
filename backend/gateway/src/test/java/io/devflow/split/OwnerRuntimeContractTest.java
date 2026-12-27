package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.devflow.split.contract.auth.AuthDecisionRequest;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.AuthDecisionStatus;
import io.devflow.split.contract.auth.InternalAuthDecisionService;
import io.devflow.split.contract.board.BoardActionOutcome;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;

/** What every owner relies on: signed forwarding from the gateway and private decisions from Auth. */
class OwnerRuntimeContractTest {
    private static final byte[] KEY = "contract-test-key".getBytes(StandardCharsets.UTF_8);
    private static final UUID ACTOR = UUID.randomUUID();
    private static final UUID MEMBER = UUID.randomUUID();
    private static final UUID STRANGER = UUID.randomUUID();
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final String JWT = "Bearer fixture-token";
    private static final String REPOSITORIES = "/api/v1/gitci/workspaces/" + WORKSPACE + "/repositories";
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final AtomicReference<MockHttpServletRequest> FORWARDED = new AtomicReference<>();
    private static final AtomicInteger UPSTREAM_CALLS = new AtomicInteger();
    private static final AtomicReference<Boolean> BROKEN = new AtomicReference<>(false);

    private static final AtomicInteger SLOW_MILLIS = new AtomicInteger();

    @TempDir static Path temp;
    private static ServletWebServerApplicationContext auth;
    private static ServletWebServerApplicationContext gateway;
    private static HttpServer upstream;

    @BeforeAll
    static void start() throws Exception {
        String key = "--devflow.split.internal-secret-file=" + Files.write(temp.resolve("key"), KEY);
        auth = run("auth", Map.of("decisions", new Decisions(), "membershipReads", new Memberships()), key);
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", exchange -> {
            try (exchange) {
                UPSTREAM_CALLS.incrementAndGet();
                var seen = new MockHttpServletRequest(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath());
                seen.setQueryString(exchange.getRequestURI().getRawQuery());
                RequestSignature.withBody(seen, exchange.getRequestBody().readAllBytes());
                exchange.getRequestHeaders().forEach((name, values) -> values.forEach(value -> seen.addHeader(name, value)));
                FORWARDED.set(seen);
                exchange.getResponseHeaders().set("ETag", "\"4\"");
                exchange.getResponseHeaders().set("Set-Cookie", "devflow_refresh_token=stolen");
                exchange.sendResponseHeaders(204, -1);
            }
        });
        upstream.start();
        gateway = gateway();
    }

    private static ServletWebServerApplicationContext gateway(String... extra) {
        var args = new ArrayList<>(List.of("--devflow.split.internal-secret-file=" + temp.resolve("key"),
                "--devflow.split.auth-url=" + base(auth),
                "--devflow.split.gitci-url=http://127.0.0.1:" + upstream.getAddress().getPort()));
        args.addAll(List.of(extra));
        return run("", Map.of(), args.toArray(String[]::new));
    }

    @AfterAll
    static void stop() {
        gateway.close();
        auth.close();
        upstream.stop(0);
        HTTP.close();
    }

    @BeforeEach
    void reset() {
        FORWARDED.set(null);
        UPSTREAM_CALLS.set(0);
        BROKEN.set(false);
        SLOW_MILLIS.set(0);
    }

    @Test
    void ownersReadRoleWorkspacesAndMembersFromAuth() {
        var board = owner("board");
        var deadline = Instant.now().plusSeconds(2);

        var access = board.checkWorkspaceAccess(session(), WORKSPACE, deadline);
        assertEquals(200, access.status());
        assertEquals(ACTOR, access.actorUserId());
        assertEquals("OWNER", access.role());
        assertEquals(403, board.checkWorkspaceAccess(session(), UUID.randomUUID(), deadline).status());

        var workspaces = board.listWorkspaces(session(), deadline);
        assertEquals(List.of(new MembershipReads.WorkspaceItem(WORKSPACE, "Demo")), workspaces.items());

        var members = board.checkMembers(session(), WORKSPACE, List.of(MEMBER, STRANGER, MEMBER), deadline);
        assertEquals(Map.of(MEMBER, true, STRANGER, false), members.members());
        assertEquals(403, owner("gitci").checkMembers(session(), WORKSPACE, List.of(MEMBER), deadline)
                .decision().status());

        BROKEN.set(true);
        assertEquals(503, board.checkWorkspaceAccess(session(), WORKSPACE, deadline).status());
        assertEquals(503, board.checkMembers(session(), WORKSPACE, List.of(MEMBER), deadline).decision().status());
        assertEquals(503, board.checkWorkspaceAccess(session(), WORKSPACE, Instant.now().minusMillis(1)).status());
    }

    @Test
    void decisionsNeedASignatureAndNeverPassTheGateway() throws Exception {
        for (String path : List.of("/internal/auth/session", "/internal/auth/me/workspaces",
                "/internal/auth/workspaces/" + WORKSPACE + "/access",
                "/internal/auth/workspaces/" + WORKSPACE + "/members/" + MEMBER)) {
            assertEquals(403, send(auth, "GET", path, Map.of("Authorization", JWT)).statusCode(), path);
            assertEquals(404, send(gateway, "GET", path, Map.of("Authorization", JWT)).statusCode(), path);
            assertEquals(404, send(auth, "POST", path, Map.of("Authorization", JWT)).statusCode(), path);
        }
    }

    @Test
    void gatewaySignsTheDeadlineAndTheClientAddressItSaw() throws Exception {
        var response = send(gateway, "GET", REPOSITORIES + "?page=1", Map.of("Authorization", JWT,
                "X-Forwarded-For", "198.51.100.7, 203.0.113.9", "Cookie", "refresh=secret", "If-Match", "\"3\""));
        assertEquals(204, response.statusCode());
        assertEquals("\"4\"", response.headers().firstValue("ETag").orElseThrow());
        var seen = FORWARDED.get();
        assertEquals("127.0.0.1", SplitRuntimeEndpoints.clientAddress(seen), "no trusted proxy is configured");
        assertNull(seen.getHeader("Cookie"));
        assertTrue(response.headers().firstValue("Set-Cookie").isEmpty(), "only Auth may set cookies");
        assertEquals("\"3\"", seen.getHeader("If-Match"));

        var gitci = owner("gitci");
        var later = Instant.now().plusSeconds(60);
        var proof = gitci.verifyGateway(seen, later);
        assertEquals(200, proof.status());
        assertTrue(proof.expiresAt().isBefore(Instant.now().plusSeconds(2)));
        assertEquals(ACTOR, gitci.verifySession(seen, later).actorUserId());

        for (String header : List.of("X-Split-Client-Ip", "X-Split-Deadline")) {
            Object original = seen.getHeader(header);
            seen.removeHeader(header);
            assertEquals(403, gitci.verifyGateway(seen, later).status(), "without " + header);
            seen.addHeader(header, header.endsWith("Ip") ? "192.0.2.1" : later.toString());
            assertEquals(403, gitci.verifyGateway(seen, later).status(), "changed " + header);
            seen.removeHeader(header);
            seen.addHeader(header, original);
        }
        assertEquals(503, gitci.verifyGateway(seen, Instant.now().minusMillis(1)).status());
    }

    @Test
    void theSignatureCoversEveryInputThatChangesTheCall() throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base(gateway) + REPOSITORIES + "?page=1"))
                .headers("Authorization", JWT, "If-Match", "\"3\"", "Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"Việt\"}")).build();
        assertEquals(204, HTTP.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
        var seen = FORWARDED.get();
        var gitci = owner("gitci");
        var later = Instant.now().plusSeconds(60);
        assertEquals(200, gitci.verifyGateway(seen, later).status());

        seen.setQueryString("page=2");
        assertEquals(403, gitci.verifyGateway(seen, later).status(), "query");
        seen.setQueryString("page=1");
        seen.setMethod("PATCH");
        assertEquals(403, gitci.verifyGateway(seen, later).status(), "method");
        seen.setMethod("POST");
        for (String header : List.of("Authorization", "If-Match", "Content-Type")) {
            Object original = seen.getHeader(header);
            seen.removeHeader(header);
            assertEquals(403, gitci.verifyGateway(seen, later).status(), "without " + header);
            seen.addHeader(header, "changed/value");
            assertEquals(403, gitci.verifyGateway(seen, later).status(), "changed " + header);
            seen.removeHeader(header);
            seen.addHeader(header, original);
        }
        for (String header : List.of("Cookie", "Idempotency-Key", "Origin")) {
            seen.addHeader(header, "added");
            assertEquals(403, gitci.verifyGateway(seen, later).status(), "added " + header);
            seen.removeHeader(header);
        }
        assertEquals(200, gitci.verifyGateway(seen, later).status());
        RequestSignature.withBody(seen, "{\"name\":\"other\"}".getBytes(StandardCharsets.UTF_8));
        assertEquals(403, gitci.verifyGateway(seen, later).status(), "body");

        var unbuffered = new MockHttpServletRequest("POST", REPOSITORIES);
        RequestSignature.sign(KEY, "gateway", "POST", REPOSITORIES, later, "127.0.0.1", name -> List.of(), new byte[0])
                .forEach(unbuffered::addHeader);
        assertEquals(200, gitci.verifyGateway(unbuffered, later).status());
        var anonymous = new MockHttpServletRequest("POST", REPOSITORIES);
        RequestSignature.sign(KEY, "gateway", "POST", REPOSITORIES, later, null, name -> List.of(), new byte[0])
                .forEach(anonymous::addHeader);
        assertEquals(403, gitci.verifyGateway(anonymous, later).status(), "no client address");
        unbuffered.setContent(new byte[] {1});
        assertEquals(403, gitci.verifyGateway(unbuffered, later).status(), "a body nobody buffered");
    }

    @Test
    void theSignatureSurvivesWhatAnHttpClientMayRewrite() throws Exception {
        assertEquals(204, send(gateway, "GET", REPOSITORIES + "?", Map.of("Authorization", JWT)).statusCode());
        assertEquals(200, owner("gitci").verifyGateway(FORWARDED.get(), Instant.now().plusSeconds(60)).status());

        var later = Instant.now().plusSeconds(60);
        var joined = new MockHttpServletRequest("GET", REPOSITORIES);
        RequestSignature.sign(KEY, "gateway", "GET", REPOSITORIES, later, "127.0.0.1",
                name -> name.equals("Cookie") ? List.of("a=1", "b=2") : List.of(), new byte[0])
                .forEach(joined::addHeader);
        joined.addHeader("Cookie", "a=1; b=2");
        assertEquals(200, owner("gitci").verifyGateway(joined, later).status());
    }

    @Test
    void signedHeadersHoldVisibleAsciiOnlyAndTheClientAddressIsNotBlank() {
        var later = Instant.now().plusSeconds(60);
        assertThrows(IllegalArgumentException.class, () -> RequestSignature.sign(KEY, "gateway", "GET", REPOSITORIES,
                later, "127.0.0.1", name -> name.equals("If-Match") ? List.of("\u00e9") : List.of(), new byte[0]));

        var request = new MockHttpServletRequest("GET", REPOSITORIES);
        RequestSignature.sign(KEY, "gateway", "GET", REPOSITORIES, later, "127.0.0.1",
                name -> name.equals("If-Match") ? List.of("?") : List.of(), new byte[0]).forEach(request::addHeader);
        request.addHeader("If-Match", "\u00e9"); // Both became "?" in ASCII.
        assertEquals(403, owner("gitci").verifyGateway(request, later).status());

        var blank = new MockHttpServletRequest("GET", REPOSITORIES);
        RequestSignature.sign(KEY, "gateway", "GET", REPOSITORIES, later, " ", name -> List.of(), new byte[0])
                .forEach(blank::addHeader);
        assertEquals(403, owner("gitci").verifyGateway(blank, later).status());
    }

    @Test
    void bodiesShareABoundedRoomAndGiveItBack() throws Exception {
        var held = new ArrayList<RequestSignature.Body>();
        try {
            int perBody = RequestSignature.MAX_BODY_BYTES / 1024 + 1;
            for (int i = 0; i < RequestSignature.BODY_ROOM_KIB / perBody; i++) {
                var body = RequestSignature.readBody(post(RequestSignature.MAX_BODY_BYTES));
                assertEquals(200, body.status());
                held.add(body);
            }
            assertEquals(503, RequestSignature.readBody(post(RequestSignature.MAX_BODY_BYTES)).status());
            assertEquals(413, RequestSignature.readBody(post(RequestSignature.MAX_BODY_BYTES + 1)).status());
        } finally {
            held.forEach(RequestSignature.Body::close);
        }
        try (var body = RequestSignature.readBody(post(RequestSignature.MAX_BODY_BYTES))) {
            assertEquals(200, body.status());
        }
        var read = post(1);
        read.setMethod("GET");
        assertEquals(400, RequestSignature.readBody(read).status());
    }

    private static MockHttpServletRequest post(int size) {
        var request = new MockHttpServletRequest("POST", REPOSITORIES);
        request.setContent(new byte[size]);
        return request;
    }

    @Test
    void anAuthProcessWithoutMembershipReadsRefusesWorkspaceCalls() {
        try (var incomplete = run("auth", Map.of("decisions", new Decisions()),
                "--devflow.split.internal-secret-file=" + temp.resolve("key"))) {
            var board = new SplitRuntimeEndpoints("board", null, null, null, null, null, base(incomplete),
                    base(incomplete), base(incomplete), base(incomplete), KEY);
            assertEquals(503, board.checkWorkspaceAccess(session(), WORKSPACE, Instant.now().plusSeconds(2)).status());
        }
    }

    @Test
    void aBoardWriteNeverStartsAfterTheGatewayDeadline() {
        var writes = new AtomicInteger();
        var writer = new SplitRuntimeEndpoints.BoardWriter() {
            @Override
            public BoardActionOutcome createTask(UUID workspace, UUID board, UUID column, String title,
                    List<UUID> assignees, UUID actor) {
                writes.incrementAndGet();
                return new BoardActionOutcome(true, 201, null, UUID.randomUUID(), 1, List.of(), false);
            }

            @Override
            public BoardActionOutcome moveTask(UUID workspace, UUID task, UUID column, long version) {
                throw new UnsupportedOperationException();
            }
        };
        var board = new SplitRuntimeEndpoints("board", null, null, null, writer, null, base(auth), base(auth),
                base(auth), base(auth), KEY);
        var payload = new SplitRuntimeEndpoints.CreateTaskPayload(WORKSPACE, UUID.randomUUID(), "Late", List.of());
        String path = "/api/v1/columns/" + UUID.randomUUID() + "/tasks";
        SLOW_MILLIS.set(600);
        assertEquals(503, board.createTask(UUID.randomUUID(), payload, signedPost(path, 300)).getStatusCode().value());
        assertEquals(0, writes.get());
        SLOW_MILLIS.set(0);
        assertEquals(201, board.createTask(UUID.randomUUID(), payload, signedPost(path, 1500)).getStatusCode().value());
        assertEquals(1, writes.get());
    }

    private static MockHttpServletRequest signedPost(String path, long millis) {
        var request = new MockHttpServletRequest("POST", path);
        request.addHeader("Authorization", JWT);
        RequestSignature.sign(KEY, "gateway", "POST", path, Instant.now().plusMillis(millis), "127.0.0.1",
                name -> name.equals("Authorization") ? List.of(JWT) : List.of(), new byte[0])
                .forEach(request::addHeader);
        return request;
    }

    @Test
    void oversizedBodiesStopAtTheGateway() throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base(gateway) + REPOSITORIES)).header("Authorization", JWT)
                .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[RequestSignature.MAX_BODY_BYTES + 1])).build();
        assertEquals(413, HTTP.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(0, UPSTREAM_CALLS.get());
    }

    @Test
    void onlyANamedProxyMayReportTheClientAddress() throws Exception {
        var forwarded = Map.of("Authorization", JWT, "X-Forwarded-For", "198.51.100.7, 203.0.113.9");
        try (var trusting = gateway("--devflow.split.trusted-proxies=127\\.0\\.0\\.1")) {
            assertEquals(204, send(trusting, "GET", REPOSITORIES, forwarded).statusCode());
            assertEquals("203.0.113.9", SplitRuntimeEndpoints.clientAddress(FORWARDED.get()));
        }
        try (var other = gateway("--devflow.split.trusted-proxies=10\\.0\\.0\\.1")) {
            assertEquals(204, send(other, "GET", REPOSITORIES, forwarded).statusCode());
            assertEquals("127.0.0.1", SplitRuntimeEndpoints.clientAddress(FORWARDED.get()));
        }
    }

    @Test
    void theProxySettingIsReadFromTheProcessEnvironment() {
        var env = new org.springframework.core.env.StandardEnvironment();
        env.getPropertySources().addFirst(new org.springframework.core.env.SystemEnvironmentPropertySource("process",
                Map.of("DEVFLOW_SPLIT_TRUSTED_PROXIES", "172\\.20\\.0\\.5")));
        var factory = new org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory();
        new Management().gatewayClientAddress(env).customize(factory);
        assertEquals(1, factory.getEngineValves().size());
    }

    @Test
    void gatewayRefusesForgedHeadersMissingSessionsAndTheWebhook() throws Exception {
        assertEquals(403, send(gateway, "GET", REPOSITORIES,
                Map.of("Authorization", JWT, "X-Split-Client-Ip", "192.0.2.1")).statusCode());
        assertEquals(401, send(gateway, "GET", REPOSITORIES, Map.of()).statusCode());
        assertEquals(401, send(gateway, "GET", REPOSITORIES, Map.of("Authorization", "Bearer revoked")).statusCode());
        assertEquals(404, send(gateway, "POST", "/api/v1/gitci/webhook/github", Map.of()).statusCode());
        assertEquals(0, UPSTREAM_CALLS.get());
    }

    @Test
    void anOwnerWithItsOwnRoutesReplacesTheInterimOnes() throws Exception {
        assertEquals(200, send(auth, "GET", "/api/v1/auth/providers", Map.of()).statusCode());
        try (var real = run("auth", Map.of("ownerRestRoutes", "service-auth"))) {
            assertEquals(404, send(real, "GET", "/api/v1/auth/providers", Map.of()).statusCode());
            assertEquals(403, send(real, "GET", "/internal/auth/session", Map.of()).statusCode());
        }
    }

    private static SplitRuntimeEndpoints owner(String name) {
        return new SplitRuntimeEndpoints(name, null, null, null, null, null, base(auth), base(auth),
                base(auth), base(auth), KEY);
    }

    private static MockHttpServletRequest session() {
        var request = new MockHttpServletRequest("GET", "/");
        request.addHeader("Authorization", JWT);
        return request;
    }

    private static HttpResponse<String> send(ServletWebServerApplicationContext server, String method, String path,
            Map<String, String> headers) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base(server) + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        headers.forEach(request::header);
        var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return response;
    }

    private static String base(ServletWebServerApplicationContext context) {
        return "http://127.0.0.1:" + context.getWebServer().getPort();
    }

    private static ServletWebServerApplicationContext run(String owner, Map<String, Object> beans, String... args) {
        var app = new SpringApplication(Management.class);
        var defaults = new HashMap<String, Object>(Management.defaults(owner));
        defaults.putAll(Map.of("server.port", "0", "management.server.port", "-1", "spring.main.banner-mode", "off"));
        app.setDefaultProperties(defaults);
        app.addInitializers(context -> {
            context.getBeanFactory().registerSingleton("ready", (BooleanSupplier) () -> true);
            context.getBeanFactory().registerSingleton("onShutdown", (Runnable) () -> { });
            beans.forEach(context.getBeanFactory()::registerSingleton);
        });
        return (ServletWebServerApplicationContext) app.run(args);
    }

    private static final class Decisions implements InternalAuthDecisionService {
        @Override
        public AuthDecisionResponse evaluate(AuthDecisionRequest request) {
            try {
                Thread.sleep(SLOW_MILLIS.get());
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
            Instant now = Instant.now();
            if (!request.operation().isPermittedCaller(request.callerService()) || request.targetWorkspaceId() != null
                    && !WORKSPACE.equals(request.targetWorkspaceId())) {
                return AuthDecisionResponse.deny(AuthDecisionStatus.DENY_FORBIDDEN, 403,
                        AuthDecisionResponse.CODE_FORBIDDEN, now);
            }
            return JWT.endsWith(request.presentedCredential())
                    ? AuthDecisionResponse.allow(ACTOR, UUID.randomUUID(), 0, request.targetWorkspaceId(),
                            request.callerService(), request.assertionId(), now, now.plusSeconds(1))
                    : AuthDecisionResponse.deny(AuthDecisionStatus.DENY_REVOKED, 401,
                            AuthDecisionResponse.CODE_SESSION_REVOKED, now);
        }

        @Override public boolean isPreboundOAuthIdentityAllowed(long id, String email) { return false; }
        @Override public void revokeSessionFamily(UUID user, UUID session) { }
        @Override public void revokeAllUserSessions(UUID user) { }
    }

    private static final class Memberships implements MembershipReads {
        @Override
        public Optional<String> role(UUID userId, UUID workspaceId) {
            failWhenBroken();
            return Optional.of("OWNER");
        }

        @Override
        public List<WorkspaceItem> workspaces(UUID userId) {
            return List.of(new WorkspaceItem(WORKSPACE, "Demo"));
        }

        @Override
        public Set<UUID> members(UUID workspaceId, List<UUID> userIds) {
            failWhenBroken();
            return Set.of(MEMBER);
        }

        private static void failWhenBroken() {
            if (BROKEN.get()) {
                throw new IllegalStateException("database is down");
            }
        }
    }
}
