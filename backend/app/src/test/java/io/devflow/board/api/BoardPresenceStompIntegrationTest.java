package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import java.lang.reflect.Type;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

/**
 * Full-app STOMP WebSocket integration tests for T-077 realtime board presence authorization,
 * live join/leave broadcasts, multi-tab deduplication, forged-SEND rejection, membership revocation,
 * and comment reaction CARD_UPDATED delivery.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class BoardPresenceStompIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private ObjectMapper json;
    @Autowired private SimpUserRegistry userRegistry;

    private final List<WebSocketStompClient> clients = new ArrayList<>();
    private UUID workspaceId;
    private UUID memberA;
    private UUID memberB;
    private UUID outsider;
    private UUID boardId;
    private UUID columnId;
    private UUID taskId;

    @BeforeEach
    void setUp() {
        memberA = insertUser("Alice");
        memberB = insertUser("Bob");
        outsider = insertUser("Mallory");
        workspaceId = UUID.randomUUID();
        boardId = UUID.randomUUID();
        columnId = UUID.randomUUID();
        taskId = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, 'Presence Workspace', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, workspaceId, "presence-" + workspaceId, memberA);
        for (UUID user : List.of(memberA, memberB)) {
            jdbc.update("""
                    INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                    VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, UUID.randomUUID(), workspaceId, user, user.equals(memberA) ? "OWNER" : "MEMBER");
        }
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, 'Presence Board', false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, boardId, workspaceId);
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, 'Todo', 0, 'TODO', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, columnId, boardId);
        jdbc.update("""
                INSERT INTO tasks(id, column_id, title, position, priority, version, is_archived,
                    task_number, created_at, updated_at)
                VALUES (?, ?, 'Presence Task', 0, 'MEDIUM', 0, false, 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, taskId, columnId);
    }

    @AfterEach
    void tearDown() {
        clients.forEach(WebSocketStompClient::stop);
        clients.clear();
    }

    @Test
    void broadcastsJoinMultiTabDeduplicationLeaveAndReactionCardUpdated() throws Exception {
        String presenceTopic = "/topic/boards/" + boardId + "/presence";
        String mutationTopic = "/topic/boards/" + boardId;

        ClientHandle alice = connect(memberA);
        alice.subscribe(presenceTopic);
        await(Duration.ofSeconds(5), "Alice initial presence broadcast",
                () -> alice.hasSnapshotWith(List.of(memberA)));

        ClientHandle bobTab1 = connect(memberB);
        bobTab1.subscribe(presenceTopic);
        await(Duration.ofSeconds(5), "Alice sees Bob join",
                () -> alice.hasSnapshotWith(List.of(memberA, memberB)));
        await(Duration.ofSeconds(5), "Bob sees Alice and Bob",
                () -> bobTab1.hasSnapshotWith(List.of(memberA, memberB)));

        // REST hydration matches active STOMP subscribers.
        mvc.perform(get("/api/v1/boards/{boardId}/presence", boardId)
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberCount").value(2));

        // Bob opens a second tab: deduplicated per user (still 2 active users).
        ClientHandle bobTab2 = connect(memberB);
        bobTab2.subscribe(presenceTopic);
        awaitSubscription(memberB, presenceTopic, 2);
        mvc.perform(get("/api/v1/boards/{boardId}/presence", boardId)
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberCount").value(2));

        // Closing Bob's second tab keeps Bob present.
        bobTab2.session.disconnect();
        awaitSubscription(memberB, presenceTopic, 1);
        mvc.perform(get("/api/v1/boards/{boardId}/presence", boardId)
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberCount").value(2));

        // Closing Bob's remaining tab broadcasts leave to Alice immediately.
        int framesBeforeLeave = alice.frames.size();
        bobTab1.session.disconnect();
        await(Duration.ofSeconds(5), "Alice sees Bob leave",
                () -> alice.frames.size() > framesBeforeLeave
                        && alice.latestUserIds().equals(List.of(memberA.toString())));

        // Reaction mutation emits CARD_UPDATED with commentReactions on /topic/boards/{boardId}.
        CopyOnWriteArrayList<Map<String, Object>> mutations = new CopyOnWriteArrayList<>();
        alice.subscribeInto(mutationTopic, mutations);
        awaitSubscription(memberA, mutationTopic, 1);

        var commentRes = mvc.perform(post("/api/v1/tasks/{taskId}/comments", taskId)
                        .header("Authorization", bearer(memberA))
                        .contentType("application/json")
                        .content("{\"content\":\"Realtime reaction\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String commentId = json.readTree(commentRes.getResponse().getContentAsString()).get("id").asText();

        mvc.perform(post("/api/v1/tasks/{taskId}/comments/{commentId}/reactions", taskId, commentId)
                        .header("Authorization", bearer(memberB))
                        .contentType("application/json")
                        .content("{\"emoji\":\"ROCKET\"}"))
                .andExpect(status().isCreated());

        await(Duration.ofSeconds(5), "CARD_UPDATED commentReactions frame", () -> mutations.stream().anyMatch(frame -> {
            if (!"CARD_UPDATED".equals(frame.get("type"))) {
                return false;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> data = (Map<String, Object>) frame.get("data");
            if (data == null) {
                return false;
            }
            @SuppressWarnings("unchecked")
            List<String> fields = (List<String>) data.get("changedFields");
            return fields != null && fields.contains("commentReactions");
        }));
    }

    @Test
    void rejectsOutsiderPresenceSubscriptionForgedSendAndEvictsRevokedMembers() throws Exception {
        String presenceTopic = "/topic/boards/" + boardId + "/presence";

        // Outsider attempting to subscribe to /presence is rejected with ACCESS_DENIED.
        assertRefused(outsider, mallory -> mallory.subscribe(presenceTopic));

        // Member attempting to SEND spoofed payload to /presence is rejected with ACCESS_DENIED.
        assertRefused(memberA, spoofer -> spoofer.session.send(presenceTopic,
                Map.of("activeUserIds", List.of(outsider.toString()))));

        // Revoked member is evicted cleanly with zero ghost presence.
        ClientHandle alice = connect(memberA);
        alice.subscribe(presenceTopic);
        ClientHandle bob = connect(memberB);
        bob.subscribe(presenceTopic);
        await(Duration.ofSeconds(5), "Both Alice and Bob present",
                () -> alice.hasSnapshotWith(List.of(memberA, memberB)));

        jdbc.update("DELETE FROM workspace_members WHERE workspace_id = ? AND user_id = ?", workspaceId, memberB);

        // REST presence query immediately prunes revoked memberB and broadcasts cleaned snapshot.
        mvc.perform(get("/api/v1/boards/{boardId}/presence", boardId)
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberCount").value(1))
                .andExpect(jsonPath("$.activeUserIds[0]").value(memberA.toString()));

        await(Duration.ofSeconds(5), "Alice sees revoked Bob evicted",
                () -> alice.latestUserIds().equals(List.of(memberA.toString())));
    }

    /**
     * The attempt must end the connection with ACCESS_DENIED and deliver nothing.
     *
     * <p>Spring closes the session right after it sends the ERROR frame. When another thread is still
     * writing CONNECTED, the frame is only buffered and the close drops it, so the client sees
     * "Connection closed" without a reason. Only that case is tried again on a new connection.
     */
    private void assertRefused(UUID userId, Consumer<ClientHandle> attempt) throws Exception {
        String reason = null;
        for (int tries = 0; tries < 5; tries++) {
            ClientHandle client = connect(userId);
            attempt.accept(client);
            await(Duration.ofSeconds(5), "the refusal", () -> client.errorMessage.get() != null);
            assertThat(client.frames).isEmpty();
            reason = client.errorMessage.get();
            if (!"Connection closed".equals(reason)) {
                break;
            }
        }
        assertThat(reason).contains("ACCESS_DENIED");
    }

    private ClientHandle connect(UUID userId) throws Exception {
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new MappingJackson2MessageConverter());
        clients.add(client);
        StompHeaders connectHeaders = new StompHeaders();
        connectHeaders.add("Authorization", bearer(userId));
        WebSocketHttpHeaders handshakeHeaders = new WebSocketHttpHeaders();
        handshakeHeaders.setOrigin("http://localhost:5173");
        ClientHandle handle = new ClientHandle();
        handle.session = client.connectAsync(
                        URI.create("ws://localhost:" + port + "/ws"),
                        handshakeHeaders,
                        connectHeaders,
                        handle.sessionHandler)
                .get(5, TimeUnit.SECONDS);
        return handle;
    }

    private void awaitSubscription(UUID userId, String destination, int expectedCount) {
        await(Duration.ofSeconds(5), "subscription count " + expectedCount + " for " + destination, () -> {
            var user = userRegistry.getUser(userId.toString());
            if (user == null) {
                return expectedCount == 0;
            }
            long count = user.getSessions().stream()
                    .flatMap(session -> session.getSubscriptions().stream())
                    .filter(sub -> destination.equals(sub.getDestination()))
                    .count();
            return count == expectedCount;
        });
    }

    private UUID insertUser(String fullName) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, created_at, updated_at)
                VALUES (?, ?, 'test-hash', ?, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, "user-" + id + "@devflow.test", fullName);
        return id;
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, "user-" + userId + "@devflow.test");
    }

    private static void await(Duration timeout, String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for " + what);
            }
            try {
                Thread.sleep(15);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for " + what, interrupted);
            }
        }
    }

    private static final class ClientHandle {
        StompSession session;
        final CopyOnWriteArrayList<Map<String, Object>> frames = new CopyOnWriteArrayList<>();
        final AtomicReference<String> errorMessage = new AtomicReference<>();

        final StompSessionHandlerAdapter sessionHandler = new StompSessionHandlerAdapter() {
            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                String message = headers.getFirst("message");
                if (message != null) {
                    errorMessage.compareAndSet(null, message);
                }
            }

            @Override
            public void handleException(StompSession session, StompCommand command,
                    StompHeaders headers, byte[] payload, Throwable exception) {
                errorMessage.compareAndSet(null, headers.getFirst("message") != null
                        ? headers.getFirst("message")
                        : exception.getMessage());
            }

            @Override
            public void handleTransportError(StompSession session, Throwable exception) {
                errorMessage.compareAndSet(null, exception.getMessage());
            }
        };

        void subscribe(String destination) {
            subscribeInto(destination, frames);
        }

        void subscribeInto(String destination, CopyOnWriteArrayList<Map<String, Object>> target) {
            session.subscribe(destination, new StompFrameHandler() {
                @Override
                public Type getPayloadType(StompHeaders headers) {
                    return Map.class;
                }

                @Override
                @SuppressWarnings("unchecked")
                public void handleFrame(StompHeaders headers, Object payload) {
                    if (payload instanceof Map<?, ?> map) {
                        target.add((Map<String, Object>) map);
                    }
                }
            });
        }

        boolean hasSnapshotWith(List<UUID> expected) {
            List<String> expectedSorted = expected.stream().map(UUID::toString).sorted().toList();
            return frames.stream().anyMatch(frame -> extractSortedUsers(frame).equals(expectedSorted));
        }

        List<String> latestUserIds() {
            if (frames.isEmpty()) {
                return List.of();
            }
            return extractSortedUsers(frames.get(frames.size() - 1));
        }

        @SuppressWarnings("unchecked")
        private static List<String> extractSortedUsers(Map<String, Object> frame) {
            Object raw = frame.get("activeUserIds");
            if (!(raw instanceof List<?> list)) {
                return List.of();
            }
            return list.stream().map(Object::toString).sorted().toList();
        }
    }
}
