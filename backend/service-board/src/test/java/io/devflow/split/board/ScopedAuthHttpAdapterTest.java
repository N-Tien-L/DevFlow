package io.devflow.split.board;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.devflow.auth.api.UserSummary;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ScopedAuthHttpAdapterTest {

    private static final Instant NOW = Instant.parse("2026-12-25T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private HttpServer server;
    private URI baseUri;
    private AtomicInteger requestCount;
    private AtomicReference<String> lastCallerHeader;
    private AtomicReference<String> lastCorrelationHeader;
    private AtomicReference<String> lastDeadlineHeader;
    private AtomicReference<String> responseBody;
    private AtomicInteger responseStatus;

    @BeforeEach
    void setUp() throws IOException {
        requestCount = new AtomicInteger();
        lastCallerHeader = new AtomicReference<>();
        lastCorrelationHeader = new AtomicReference<>();
        lastDeadlineHeader = new AtomicReference<>();
        responseBody = new AtomicReference<>("{}");
        responseStatus = new AtomicInteger(200);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/auth/", this::handle);
        server.start();
        baseUri = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        requestCount.incrementAndGet();
        lastCallerHeader.set(exchange.getRequestHeaders().getFirst(SplitAuthHeaders.HEADER_CALLER_SERVICE));
        lastCorrelationHeader.set(exchange.getRequestHeaders().getFirst(SplitAuthHeaders.HEADER_CORRELATION_ID));
        lastDeadlineHeader.set(exchange.getRequestHeaders().getFirst(SplitAuthHeaders.HEADER_DEADLINE_EPOCH_MS));

        byte[] bytes = responseBody.get().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(responseStatus.get(), bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Test
    void rejectsAllScopedReadsInsideActiveWriteTransactionWithoutNetworkCall() {
        ScopedAuthHttpAdapter adapter = new ScopedAuthHttpAdapter(
                baseUri, 250, 1500, CLOCK, () -> "corr-tx-guard");
        UUID userId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();

        try (WriteTransactionNetworkGuard.Scope scope = WriteTransactionNetworkGuard.enterWriteTransaction()) {
            assertTrue(WriteTransactionNetworkGuard.isWriteTransactionActive());
            assertThrows(IllegalStateException.class, () -> adapter.findUser(userId));
            assertThrows(IllegalStateException.class, () -> adapter.findUsers(List.of(userId)));
            assertThrows(IllegalStateException.class, () -> adapter.findWorkspacesForUser(userId));
            assertThrows(IllegalStateException.class, () -> adapter.isWorkspaceMember(userId, workspaceId));
            assertTrue(scope.networkCallAttempted());
        }

        assertFalse(WriteTransactionNetworkGuard.isWriteTransactionActive());
        assertEquals(0, requestCount.get());
    }

    @Test
    void nestedWriteTransactionScopesStayActiveUntilOutermostCloses() {
        try (WriteTransactionNetworkGuard.Scope outer = WriteTransactionNetworkGuard.enterWriteTransaction()) {
            assertTrue(WriteTransactionNetworkGuard.isWriteTransactionActive());
            try (WriteTransactionNetworkGuard.Scope inner = WriteTransactionNetworkGuard.enterWriteTransaction()) {
                assertTrue(WriteTransactionNetworkGuard.isWriteTransactionActive());
                inner.close();
                inner.close();
            }
            assertTrue(WriteTransactionNetworkGuard.isWriteTransactionActive());
            assertFalse(outer.networkCallAttempted());
        }
        assertFalse(WriteTransactionNetworkGuard.isWriteTransactionActive());
    }

    @Test
    void enforcesMaxBatchCapOf100AndFailsIncompleteBatchAsUnit() {
        ScopedAuthHttpAdapter adapter = new ScopedAuthHttpAdapter(
                baseUri, 300, 2000, CLOCK, () -> "corr-batch");

        List<UUID> oversized = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            oversized.add(UUID.randomUUID());
        }
        assertThrows(IllegalArgumentException.class, () -> adapter.findUsers(oversized));
        assertEquals(0, requestCount.get());

        UUID userId = UUID.randomUUID();
        responseBody.set("""
                {"complete":false,"users":[{"id":"%s","email":"a@example.test","fullName":"A"}]}
                """.formatted(userId));
        assertThrows(IllegalStateException.class, () -> adapter.findUsers(List.of(userId)));

        responseStatus.set(503);
        responseBody.set("{\"title\":\"unavailable\"}");
        assertThrows(IllegalStateException.class, () -> adapter.findUsers(List.of(userId)));

        responseStatus.set(200);
        responseBody.set("""
                {"complete":true,"users":[{"id":"%s","email":"a@example.test"}]}
                """.formatted(userId));
        assertThrows(IllegalStateException.class, () -> adapter.findUsers(List.of(userId)));
    }

    @Test
    void propagatesHeadersAndBudgetForPermittedReads() {
        ScopedAuthHttpAdapter adapter = new ScopedAuthHttpAdapter(
                baseUri, 300, 1800, CLOCK, () -> "corr-12345");
        UUID userId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();

        responseBody.set("""
                {"complete":true,"users":[{"id":"%s","email":"u@example.test","fullName":"User One"}]}
                """.formatted(userId));
        Map<UUID, UserSummary> users = adapter.findUsers(List.of(userId));
        assertEquals("u@example.test", users.get(userId).email());
        assertEquals("board", lastCallerHeader.get());
        assertEquals("corr-12345", lastCorrelationHeader.get());
        assertEquals(Long.toString(NOW.plusMillis(1800).toEpochMilli()), lastDeadlineHeader.get());

        responseBody.set("""
                [{"id":"%s","name":"Alpha","slug":"alpha","role":"OWNER","createdAt":"2026-12-25T10:00:00Z"}]
                """.formatted(workspaceId));
        List<WorkspaceSummary> workspaces = adapter.findWorkspacesForUser(userId);
        assertEquals(1, workspaces.size());
        assertEquals(workspaceId, workspaces.get(0).id());

        responseBody.set("{\"member\":true}");
        assertTrue(adapter.isWorkspaceMember(userId, workspaceId));

        responseStatus.set(404);
        assertFalse(adapter.isWorkspaceMember(userId, workspaceId));
    }

    @Test
    void failsClosedOnUngrantedAuthApiOperationsAndInvalidBudgets() {
        ScopedAuthHttpAdapter adapter = new ScopedAuthHttpAdapter(
                baseUri, 300, 2000, CLOCK, () -> "corr-closed");

        IllegalStateException emailEx = assertThrows(
                IllegalStateException.class, () -> adapter.findVerifiedEmail(UUID.randomUUID()));
        assertTrue(emailEx.getMessage().contains("Appendix A"));

        IllegalStateException githubEx = assertThrows(
                IllegalStateException.class, () -> adapter.findUserIdByGitHubId(42L));
        assertTrue(githubEx.getMessage().contains("Appendix A"));

        assertThrows(IllegalArgumentException.class,
                () -> new ScopedAuthHttpAdapter(baseUri, 301, 2000, CLOCK, () -> "x"));
        assertThrows(IllegalArgumentException.class,
                () -> new ScopedAuthHttpAdapter(baseUri, 300, 2001, CLOCK, () -> "x"));
        assertThrows(IllegalArgumentException.class,
                () -> new ScopedAuthHttpAdapter(baseUri, 250, 200, CLOCK, () -> "x"));
    }
}
