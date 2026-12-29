package io.devflow.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.auth.internal.security.JwtTokenProvider;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

/**
 * Verifies M-003 WebSocket/STOMP {@code /ws} origin handling and JWT {@code CONNECT} authentication
 * for native mobile clients (no {@code Origin} header) while keeping CSWSH allowlisting intact for
 * browsers and sandboxed WebViews ({@code Origin: null}).
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@DisplayName("WebSocket /ws native mobile Origin handling and STOMP CONNECT auth")
class WebSocketNativeOriginIntegrationTest {

    private static final String ALLOWED_ORIGIN = "http://localhost:5173";
    private static final String DISALLOWED_ORIGIN = "https://evil.example";
    private static final String NOTIFICATION_QUEUE = "/user/queue/notifications";
    private static final SecureRandom RANDOM = new SecureRandom();

    @LocalServerPort
    private int port;

    @Autowired
    private JwtTokenProvider tokenProvider;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private SimpUserRegistry userRegistry;

    private final List<WebSocketStompClient> clients = new ArrayList<>();
    private UUID userId;
    private String userEmail;

    @BeforeEach
    void createUser() {
        userId = UUID.randomUUID();
        userEmail = "ws-origin-" + userId + "@devflow.test";
        // H2 schema comes from JPA entities (test profile), so audit columns have no defaults.
        jdbc.update(
                "INSERT INTO users(id, email, password_hash, full_name, status, created_at, updated_at) "
                        + "VALUES (?, ?, 'test-hash', 'WS Origin Probe', 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                userId,
                userEmail);
    }

    @AfterEach
    void stopClients() {
        clients.forEach(WebSocketStompClient::stop);
        clients.clear();
    }

    @Test
    @DisplayName("Raw /ws upgrade allows absent Origin header for native mobile clients")
    void rawHandshakeAllowsAbsentOrigin() throws Exception {
        HandshakeResponse response = rawHandshake(null);

        assertThat(response.statusCode()).isEqualTo(101);
        assertThat(response.upgradeHeader()).isEqualToIgnoringCase("websocket");
    }

    @Test
    @DisplayName("Raw /ws upgrade allows explicitly configured browser Origin")
    void rawHandshakeAllowsConfiguredBrowserOrigin() throws Exception {
        HandshakeResponse response = rawHandshake(ALLOWED_ORIGIN);

        assertThat(response.statusCode()).isEqualTo(101);
        assertThat(response.upgradeHeader()).isEqualToIgnoringCase("websocket");
    }

    @Test
    @DisplayName("Raw /ws upgrade rejects disallowed browser Origin with HTTP 403")
    void rawHandshakeRejectsDisallowedBrowserOriginWith403() throws Exception {
        HandshakeResponse response = rawHandshake(DISALLOWED_ORIGIN);

        assertThat(response.statusCode()).isEqualTo(403);
    }

    @Test
    @DisplayName("Raw /ws upgrade rejects literal Origin: null with HTTP 403")
    void rawHandshakeRejectsLiteralNullOriginWith403() throws Exception {
        HandshakeResponse response = rawHandshake("null");

        assertThat(response.statusCode()).isEqualTo(403);
    }

    @Test
    @DisplayName("Raw /ws upgrade rejects empty Origin header with HTTP 403")
    void rawHandshakeRejectsEmptyOriginWith403() throws Exception {
        HandshakeResponse response = rawHandshake("");

        assertThat(response.statusCode()).isEqualTo(403);
    }

    @Test
    @DisplayName("STOMP CONNECT succeeds without Origin using valid access JWT")
    void stompConnectSucceedsWithoutOriginUsingValidJwt() throws Exception {
        WebSocketHttpHeaders handshakeHeaders = new WebSocketHttpHeaders();
        StompHeaders connectHeaders = bearerConnectHeaders(tokenProvider.generateAccessToken(userId, userEmail));
        ErrorProbe probe = new ErrorProbe();

        StompSession session = connectAsync(handshakeHeaders, connectHeaders, probe).get(5, TimeUnit.SECONDS);

        assertThat(session.isConnected()).isTrue();
        session.subscribe(NOTIFICATION_QUEUE, new StompSessionHandlerAdapter() { });
        await(Duration.ofSeconds(5), "notification subscription without Origin for " + userId, () -> {
            var user = userRegistry.getUser(userId.toString());
            return user != null && user.getSessions().stream()
                    .flatMap(s -> s.getSubscriptions().stream())
                    .anyMatch(sub -> NOTIFICATION_QUEUE.equals(sub.getDestination()));
        });
        assertThat(probe.errorMessage.get()).isNull();
        session.disconnect();
    }

    @Test
    @DisplayName("STOMP CONNECT succeeds with allowed browser Origin using valid access JWT")
    void stompConnectSucceedsWithAllowedBrowserOrigin() throws Exception {
        WebSocketHttpHeaders handshakeHeaders = new WebSocketHttpHeaders();
        handshakeHeaders.setOrigin(ALLOWED_ORIGIN);
        StompHeaders connectHeaders = bearerConnectHeaders(tokenProvider.generateAccessToken(userId, userEmail));
        ErrorProbe probe = new ErrorProbe();

        StompSession session = connectAsync(handshakeHeaders, connectHeaders, probe).get(5, TimeUnit.SECONDS);

        assertThat(session.isConnected()).isTrue();
        assertThat(probe.errorMessage.get()).isNull();
        session.disconnect();
    }

    @Test
    @DisplayName("STOMP client fails handshake for disallowed Origin and literal Origin: null")
    void stompConnectRejectsDisallowedAndLiteralNullOrigins() {
        String token = tokenProvider.generateAccessToken(userId, userEmail);
        for (String rejectedOrigin : List.of(DISALLOWED_ORIGIN, "null")) {
            WebSocketHttpHeaders handshakeHeaders = new WebSocketHttpHeaders();
            handshakeHeaders.setOrigin(rejectedOrigin);
            CompletableFuture<StompSession> future = connectAsync(
                    handshakeHeaders, bearerConnectHeaders(token), new ErrorProbe());

            assertThatThrownBy(() -> future.get(5, TimeUnit.SECONDS))
                    .as("Origin '%s' must be rejected during WebSocket handshake", rejectedOrigin)
                    .isInstanceOf(ExecutionException.class);
        }
    }

    @Test
    @DisplayName("STOMP CONNECT without Origin rejects missing Authorization header with AUTH_REQUIRED")
    void stompConnectRejectsMissingAuthorizationHeaderWithoutOrigin() throws Exception {
        WebSocketHttpHeaders handshakeHeaders = new WebSocketHttpHeaders();
        StompHeaders connectHeaders = new StompHeaders();
        ErrorProbe probe = new ErrorProbe();

        CompletableFuture<StompSession> future = connectAsync(handshakeHeaders, connectHeaders, probe);

        assertThatThrownBy(() -> future.get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class);
        assertThat(probe.errorReceived.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(probe.errorMessage.get()).contains("AUTH_REQUIRED");
    }

    @Test
    @DisplayName("STOMP CONNECT without Origin rejects invalid JWT with AUTH_INVALID")
    void stompConnectRejectsInvalidJwtWithoutOrigin() throws Exception {
        WebSocketHttpHeaders handshakeHeaders = new WebSocketHttpHeaders();
        StompHeaders connectHeaders = bearerConnectHeaders("not-a-valid-jwt");
        ErrorProbe probe = new ErrorProbe();

        CompletableFuture<StompSession> future = connectAsync(handshakeHeaders, connectHeaders, probe);

        assertThatThrownBy(() -> future.get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class);
        assertThat(probe.errorReceived.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(probe.errorMessage.get()).contains("AUTH_INVALID");
    }

    private CompletableFuture<StompSession> connectAsync(
            WebSocketHttpHeaders handshakeHeaders,
            StompHeaders connectHeaders,
            ErrorProbe probe) {
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new MappingJackson2MessageConverter());
        clients.add(client);
        return client.connectAsync(
                URI.create("ws://localhost:" + port + "/ws"),
                handshakeHeaders,
                connectHeaders,
                probe);
    }

    private static StompHeaders bearerConnectHeaders(String token) {
        StompHeaders headers = new StompHeaders();
        headers.add("Authorization", "Bearer " + token);
        return headers;
    }

    private HandshakeResponse rawHandshake(String originHeaderValue) throws Exception {
        byte[] nonce = new byte[16];
        RANDOM.nextBytes(nonce);
        String wsKey = Base64.getEncoder().encodeToString(nonce);

        StringBuilder request = new StringBuilder()
                .append("GET /ws HTTP/1.1\r\n")
                .append("Host: localhost:").append(port).append("\r\n")
                .append("Upgrade: websocket\r\n")
                .append("Connection: Upgrade\r\n")
                .append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
                .append("Sec-WebSocket-Version: 13\r\n");
        if (originHeaderValue != null) {
            request.append("Origin: ").append(originHeaderValue).append("\r\n");
        }
        request.append("\r\n");

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
            socket.setSoTimeout(5_000);
            OutputStream out = socket.getOutputStream();
            out.write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.flush();

            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
            String statusLine = reader.readLine();
            assertThat(statusLine).as("HTTP upgrade status line").isNotNull();
            String[] parts = statusLine.split(" ");
            assertThat(parts.length).as("HTTP status line format: %s", statusLine).isGreaterThanOrEqualTo(2);
            int statusCode = Integer.parseInt(parts[1]);

            String upgradeHeader = null;
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase("Upgrade")) {
                    upgradeHeader = line.substring(colon + 1).trim();
                }
            }
            return new HandshakeResponse(statusCode, upgradeHeader);
        }
    }

    private static void await(Duration timeout, String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for " + what);
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted waiting for " + what, e);
            }
        }
    }

    private record HandshakeResponse(int statusCode, String upgradeHeader) { }

    private static final class ErrorProbe extends StompSessionHandlerAdapter {
        private final CountDownLatch errorReceived = new CountDownLatch(1);
        private final AtomicReference<String> errorMessage = new AtomicReference<>();

        @Override
        public void handleFrame(StompHeaders headers, Object payload) {
            errorMessage.set(headers.getFirst("message"));
            errorReceived.countDown();
        }
    }
}
