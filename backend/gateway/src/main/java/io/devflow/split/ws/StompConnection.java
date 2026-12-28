package io.devflow.split.ws;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.RealtimeTarget;
import io.devflow.split.RealtimeViewer;
import io.devflow.split.SplitRuntimeEndpoints.RealtimeAccess;
import io.devflow.split.SplitRuntimeEndpoints.RealtimeBoard;
import io.devflow.split.SplitRuntimeEndpoints.RealtimeSession;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import io.devflow.split.contract.route.RouteTransport;
import jakarta.websocket.CloseReason;
import jakarta.websocket.CloseReason.CloseCodes;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.Session;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/** One negotiated STOMP session. Authorization and socket I/O run outside the state monitor. */
public final class StompConnection extends Endpoint {
    static final CloseReason UNAVAILABLE = reason(CloseCodes.TRY_AGAIN_LATER, "STOMP_ACCESS_UNAVAILABLE");
    static final CloseReason SHUTDOWN = reason(CloseCodes.GOING_AWAY, "STOMP_SHUTDOWN");
    static final CloseReason CROWDED = reason(CloseCodes.TRY_AGAIN_LATER, "STOMP_SOCKET_LIMIT");
    private static final CloseReason DISCONNECTED = reason(CloseCodes.NORMAL_CLOSURE, "STOMP_DISCONNECTED");
    private static final CloseReason SLOW = reason(CloseCodes.TRY_AGAIN_LATER, "STOMP_SLOW_CONSUMER");
    private static final CloseReason EXPIRED = reason(CloseCodes.VIOLATED_POLICY, "STOMP_SESSION_ENDED");
    private static final CloseReason RESET = reason(CloseCodes.TRY_AGAIN_LATER, "STOMP_RELAY_RESET");
    private static final CloseReason SILENT = reason(CloseCodes.VIOLATED_POLICY, "STOMP_HEARTBEAT_TIMEOUT");
    private static final String RATE_LIMITED = "STOMP_RATE_LIMITED";
    private static final long CONNECT_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(10);
    /** Longest time a socket stays open while nobody can say whether its session is still live. */
    private static final long UNCONFIRMED_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static final long SEND_TIMEOUT_MILLIS = 500;
    private static final int MAX_IDENTIFIER_LENGTH = 256;
    private static final String CHAT_SEND = "/app/chat";
    private static final String CHAT_CANCEL = "/app/chat/cancel";
    private static final ObjectMapper JWT_JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    private final GatewayStompHandshakePolicy policy;
    private final StompSessions sessions;
    private final RealtimeAccess access;
    private final String clientAddress;
    private final Map<String, Subscription> subscriptions = new LinkedHashMap<>();
    private final ArrayDeque<Outgoing> outbound = new ArrayDeque<>();
    // Room for a full set of subscriptions and one keepalive per queued frame, then far more than heartbeats need.
    private final RateLimit inbound = new RateLimit(200, 20);
    private Session socket;
    private UUID user;
    private String authorization;
    private Instant tokenExpiry;
    private long outgoingInterval;
    private long incomingTimeout;
    private long lastSent;
    private long lastReceived;
    /** Names this socket to Board. The client neither chooses nor sees it. */
    private final UUID connectionId = UUID.randomUUID();
    private long lastSessionCheck;
    private long lastBoardCheck;
    private long lastRenewal;
    private long sessionConfirmed;
    private long boardsConfirmed;
    private boolean checkingSession;
    private boolean checkingBoards;
    private boolean writing;
    private boolean ending;
    private boolean closed;

    StompConnection(GatewayStompHandshakePolicy policy, StompSessions sessions, RealtimeAccess access,
                    String clientAddress) {
        this.policy = policy;
        this.sessions = sessions;
        this.access = access;
        this.clientAddress = clientAddress;
    }

    String clientAddress() {
        return clientAddress;
    }

    @Override
    public void onOpen(Session session, EndpointConfig config) {
        session.setMaxTextMessageBufferSize(StompFrame.MAX_CLIENT_BYTES);
        session.setMaxBinaryMessageBufferSize(StompFrame.MAX_CLIENT_BYTES);
        // The STOMP timer tracks client traffic independently of outgoing writes and WebSocket pings.
        session.setMaxIdleTimeout(0);
        session.getAsyncRemote().setSendTimeout(SEND_TIMEOUT_MILLIS);
        session.getUserProperties().put("org.apache.tomcat.websocket.BLOCKING_SEND_TIMEOUT", SEND_TIMEOUT_MILLIS);
        session.getUserProperties().put("org.apache.tomcat.websocket.SESSION_CLOSE_TIMEOUT", SEND_TIMEOUT_MILLIS);
        synchronized (this) {
            socket = session;
            lastSent = lastReceived = System.nanoTime();
            if (!sessions.open(this)) {
                reject(503, "STOMP_SOCKET_LIMIT");
                return;
            }
        }
        try {
            session.addMessageHandler(String.class, this::handle);
            // React Native cuts text messages at the NUL terminator, so its STOMP clients send binary ones.
            session.addMessageHandler(ByteBuffer.class, this::handleBinary);
        } catch (RuntimeException failed) {
            // The container may not report a close for an endpoint that never opened.
            closeNow(UNAVAILABLE);
            throw failed;
        }
    }

    private void handleBinary(ByteBuffer raw) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(raw).toString();
        } catch (CharacterCodingException malformed) {
            reject(400, "STOMP_INVALID_FRAME");
            return;
        }
        handle(text);
    }

    private void handle(String raw) {
        synchronized (this) {
            if (ending || closed) return;
            if (!inbound.take(System.nanoTime())) {
                reject(429, RATE_LIMITED);
                return;
            }
        }
        if (raw.isEmpty()) return;
        StompFrame frame;
        try {
            frame = StompFrame.parse(raw);
            if (frame != null && frame.headers().containsKey("receipt") && !identifier(frame.headers().get("receipt"))) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException invalid) {
            reject(400, "STOMP_INVALID_FRAME");
            return;
        }
        boolean connected;
        synchronized (this) {
            if (ending || closed) return;
            // Byte-level keepalives do not extend the time allowed for the opening CONNECT.
            if (user != null) lastReceived = System.nanoTime();
            connected = user != null;
        }
        if (frame == null) return;
        if (!connected) {
            if ("CONNECT".equals(frame.command()) || "STOMP".equals(frame.command())) {
                connect(frame);
            } else {
                reject(403, "STOMP_COMMAND_DENIED");
            }
            return;
        }
        switch (frame.command()) {
            case "SUBSCRIBE" -> subscribe(frame);
            case "UNSUBSCRIBE" -> unsubscribe(frame);
            case "SEND" -> send(frame);
            case "DISCONNECT" -> finish(frame.headers().get("receipt"), DISCONNECTED);
            default -> reject(403, "STOMP_COMMAND_DENIED");
        }
    }

    private void connect(StompFrame frame) {
        if (!sessions.mayConnect(clientAddress, System.nanoTime())) {
            reject(429, RATE_LIMITED);
            return;
        }
        String bearer = frame.headers().get("Authorization");
        var credential = policy.evaluateTransportCredential(RouteTransport.STOMP, "/ws", bearer);
        if (!credential.allowed()) {
            reject(credential.httpStatus(), credential.problemCode());
            return;
        }
        String version = frame.headers().getOrDefault("accept-version", "");
        if (!List.of(version.split(",")).contains("1.2")) {
            reject(400, "STOMP_VERSION_REQUIRED");
            return;
        }
        long clientOutgoing;
        long clientIncoming;
        try {
            var heartbeat = frame.headers().getOrDefault("heart-beat", "0,0").split(",", -1);
            if (heartbeat.length != 2) throw new IllegalArgumentException();
            clientOutgoing = heartbeatMillis(heartbeat[0]);
            clientIncoming = heartbeatMillis(heartbeat[1]);
            // Such a client would be closed as silent. One without the header may still send its own keepalives.
            if (clientOutgoing == 0 && frame.headers().containsKey("heart-beat")) throw new IllegalArgumentException();
        } catch (IllegalArgumentException malformed) {
            reject(400, "STOMP_INVALID_HEARTBEAT");
            return;
        }

        String authHeader = "Bearer " + bearer.strip().substring(7).strip();
        Instant deadline = Instant.now().plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS);
        var decision = verify(authHeader, deadline);
        if (!allowed(decision, null)) {
            switch (decision.status()) {
                case 401 -> reject(401, GatewayStompHandshakePolicy.CODE_STOMP_AUTH_REQUIRED);
                case 403 -> reject(403, "STOMP_AUTH_FORBIDDEN");
                default -> reject(503, "STOMP_AUTH_UNAVAILABLE");
            }
            return;
        }
        // Auth has verified the token. Its decision lifetime is shorter than the token lifetime.
        Instant expiry = tokenExpiry(authHeader.substring(7));
        if (expiry == null || !Instant.now().isBefore(expiry)) {
            reject(401, GatewayStompHandshakePolicy.CODE_STOMP_AUTH_REQUIRED);
            return;
        }

        synchronized (this) {
            if (ending || closed) return;
            int status = sessions.identify(this, decision.userId());
            if (status != 200) {
                reject(status, "STOMP_SOCKET_LIMIT");
                return;
            }
            user = decision.userId();
            authorization = authHeader;
            tokenExpiry = expiry;
            long heartbeat = sessions.heartbeatMillis();
            outgoingInterval = clientIncoming == 0 ? 0 : TimeUnit.MILLISECONDS.toNanos(Math.max(clientIncoming, heartbeat));
            incomingTimeout = TimeUnit.MILLISECONDS.toNanos(2 * Math.max(clientOutgoing, heartbeat));
            lastReceived = lastRenewal = System.nanoTime();
            lastSessionCheck = lastBoardCheck = sessionConfirmed = boardsConfirmed = lastReceived;
            enqueue(control("CONNECTED\nversion:1.2\nheart-beat:" + heartbeat + "," + heartbeat + "\n\n\0"));
        }
    }

    private void subscribe(StompFrame frame) {
        var headers = frame.headers();
        String id = headers.get("id");
        String destination = headers.get("destination");
        RealtimeTarget target;
        Actor actor;
        synchronized (this) {
            if (ending || closed) return;
            target = RealtimeTarget.parse(destination, RealtimeTarget.userQueue(destination) ? user : null);
            if (target == null || !identifier(id) || subscriptions.size() >= StompSessions.SUBSCRIPTIONS_PER_SOCKET
                    || subscriptions.containsKey(id) || target.presence() && !select(target).isEmpty() || !"auto".equals(headers.getOrDefault("ack", "auto"))) {
                refuse(403);
                return;
            }
            if (!sessions.maySubscribe(user, System.nanoTime())) {
                sessions.refused();
                reject(429, RATE_LIMITED);
                return;
            }
            actor = actor();
        }

        Instant deadline = deadline(actor.expiry(), null);
        RealtimeSession decision = verify(actor.authorization(), deadline);
        if (!allowed(decision, actor.user())) {
            refuse(decision.status() == 401 || decision.status() == 403 ? 403 : 503);
            return;
        }
        RealtimeBoard board = board(target, actor, decision.validUntil());
        int status = board.status();
        synchronized (this) {
            if (ending || closed) return;
            if (status != 200 || !Instant.now().isBefore(decision.validUntil())) {
                refuse(status == 401 || status == 403 || status == 404 ? 403 : 503);
                return;
            }
            var subscription = new Subscription(id, destination, target, UUID.randomUUID(), board.workspaceId());
            subscriptions.put(id, subscription);
            sessions.subscriptions(1);
            announce(subscription, board.workspaceId(), true);
            acknowledge(headers.get("receipt"));
        }
    }

    private synchronized void unsubscribe(StompFrame frame) {
        if (closed || ending) return;
        var id = frame.headers().get("id");
        if (!identifier(id)) {
            reject(400, "STOMP_INVALID_FRAME");
            return;
        }
        var removed = subscriptions.remove(id);
        if (removed != null) {
            sessions.subscriptions(-1);
            announce(removed, removed.workspace(), false);
            if (removed.target().chat() && select(removed.target()).isEmpty()) sessions.chatReaderLeft(this);
        }
        acknowledge(frame.headers().get("receipt"));
    }

    /** Clients may send to the two chat destinations and nowhere else. */
    private void send(StompFrame frame) {
        String destination = frame.headers().get("destination");
        boolean question = CHAT_SEND.equals(destination);
        if (!question && !CHAT_CANCEL.equals(destination)) {
            reject(403, "STOMP_COMMAND_DENIED");
            return;
        }
        Actor actor;
        synchronized (this) {
            if (ending || closed) return;
            if (question && select(RealtimeTarget.chat(user)).isEmpty()) {
                // The answer ends with its reader, so there must be one first.
                reject(403, "STOMP_CHAT_NOT_SUBSCRIBED");
                return;
            }
            actor = actor();
        }
        var chats = sessions.chats();
        if (question ? chats.admits(actor.user(), frame.body()) : chats.answers(actor.user(), frame.body())) {
            // As in the monolith, a session that ended may neither ask nor stop the answer of another session. AI checks
            // the session and the membership itself before it does anything.
            var decision = verify(actor.authorization(), deadline(actor.expiry(), null));
            if (!allowed(decision, actor.user())) {
                if (decision.status() == 401 || decision.status() == 403) closeNow(EXPIRED);
                else if (question) chats.unverified(actor.user(), frame.body());
                return;
            }
            if (question) chats.start(this, actor.user(), actor.authorization(), access, frame.body());
            else chats.cancel(actor.user(), frame.body());
        }
        synchronized (this) {
            if (ending || closed) return;
            acknowledge(frame.headers().get("receipt"));
        }
    }

    synchronized List<Subscription> select(RealtimeTarget target) {
        if (ending || closed) return List.of();
        return subscriptions.values().stream().filter(subscription -> subscription.target().equals(target)).toList();
    }

    synchronized void invalidate(RealtimeTarget target, int messages) {
        int affected = select(target).size();
        if (affected > 0) {
            sessions.dropped(affected * messages);
            closeNow(RESET);
        }
    }

    /**
     * Returns false only for a chat frame whose reader nobody could check. That socket stays open, so the stream can
     * still end with an ERROR frame. A socket that waits for hints is closed instead, because it has to refetch.
     * {@code wanted} runs with this socket's monitor held, so it must not call any socket.
     */
    boolean deliver(RealtimeTarget target, List<Subscription> selected, List<StompSessions.Payload> messages,
                    Instant relayDeadline, BooleanSupplier wanted) {
        Actor actor;
        synchronized (this) {
            if (closed || ending) return true;
            actor = actor();
        }
        Instant deadline = deadline(actor.expiry(), relayDeadline);
        var decision = verify(actor.authorization(), deadline);
        if (!allowed(decision, actor.user())) {
            sessions.dropped(selected.size() * messages.size());
            boolean refused = decision.status() == 401 || decision.status() == 403;
            if (target.chat() && !refused) return false;
            closeNow(refused ? EXPIRED : UNAVAILABLE);
            return true;
        }
        int accessStatus = board(target, actor, decision.validUntil()).status();
        if (accessStatus != 200 || !Instant.now().isBefore(decision.validUntil())) {
            sessions.dropped(selected.size() * messages.size());
            if (target.chat()) return false; // Only the time ran out: there is no board to ask.
            closeNow(accessStatus == 401 || accessStatus == 403 || accessStatus == 404 ? EXPIRED : UNAVAILABLE);
            return true;
        }
        synchronized (this) {
            if (closed || ending || !wanted.getAsBoolean()) return true;
            var live = selected.stream().filter(this::current).toList();
            if (live.size() * messages.size() > StompSessions.FRAMES_PER_SOCKET - outbound.size()) {
                sessions.dropped(live.size() * messages.size());
                closeNow(SLOW);
                return true;
            }
            for (var payload : messages) {
                for (var subscription : live) {
                    if (!enqueue(message(subscription, payload, decision.validUntil()))) return true;
                }
            }
        }
        return true;
    }

    /** A frame of the gateway itself. It says only how a stream ended, so it needs no new decision about the reader. */
    synchronized void say(RealtimeTarget target, StompSessions.Payload payload, BooleanSupplier wanted) {
        if (!wanted.getAsBoolean()) return;
        for (var subscription : select(target)) {
            if (!enqueue(message(subscription, payload, null))) return;
        }
    }

    private static Outgoing message(Subscription subscription, StompSessions.Payload payload, Instant validUntil) {
        return new Outgoing(StompFrame.encode("MESSAGE", Map.of(
                "destination", subscription.destination(), "subscription", subscription.id(),
                "message-id", UUID.randomUUID().toString(), "content-type", "application/json",
                "content-length", payload.length()), payload.json()), subscription, validUntil, null);
    }

    private void announce(Subscription subscription, UUID workspace, boolean present) {
        if (!subscription.target().presence()) return;
        sessions.announce(subscription.target().boardId(), new RealtimeViewer(present, workspace, user, connectionId,
                subscription.key(), tokenExpiry));
    }

    /**
     * Ends a quiet socket after its session ends. Auth sends no message for this, so nothing can get lost.
     * An unavailable dependency only skips a check. The time limit for unconfirmed sockets still runs.
     */
    private void checkSession(long clockOffset) {
        try {
            long started = System.nanoTime() + clockOffset;
            Actor actor;
            synchronized (this) {
                if (closed || ending) return;
                actor = actor();
            }
            var decision = verify(actor.authorization(), deadline(actor.expiry(), null));
            synchronized (this) {
                if (allowed(decision, actor.user())) sessionConfirmed = started;
                else if (decision.status() == 401 || decision.status() == 403) closeNow(EXPIRED);
            }
        } finally {
            synchronized (this) {
                checkingSession = false;
            }
        }
    }

    /**
     * Ends a quiet socket after it loses a subscribed board, independently of the session check, so that a slow
     * Board cannot delay that one. A renewal also repeats the viewers, because Board drops those not repeated.
     */
    private void checkBoards(long clockOffset, boolean renewal) {
        try {
            long started = System.nanoTime() + clockOffset;
            Map<UUID, List<Subscription>> boards;
            Actor actor;
            synchronized (this) {
                if (closed || ending) return;
                boards = subscriptions.values().stream().filter(item -> item.target().boardId() != null)
                        .collect(Collectors.groupingBy(item -> item.target().boardId()));
                actor = actor();
            }
            // Many slow boards on one socket must not hold this thread for long.
            var limit = Instant.now().plusMillis(3 * SplitAuthHeaders.INTERNAL_BUDGET_MS);
            for (var subscribed : boards.values()) {
                var viewers = subscribed.stream().filter(item -> item.target().presence()).toList();
                var target = (viewers.isEmpty() ? subscribed : viewers).getFirst().target();
                var until = deadline(actor.expiry(), limit);
                if (!Instant.now().isBefore(until)) return;
                var board = board(target, actor, until);
                synchronized (this) {
                    if (closed || ending) return;
                    // Board asks Auth about the session with every read.
                    if (board.status() == 401) {
                        closeNow(EXPIRED);
                        return;
                    }
                    // The client may have left this board in the meantime.
                    if (subscribed.stream().noneMatch(this::current)) continue;
                    if (board.status() == 403 || board.status() == 404) {
                        closeNow(EXPIRED);
                        return;
                    }
                    if (board.status() != 200 || !Instant.now().isBefore(until)) return;
                    if (renewal) {
                        viewers.stream().filter(this::current)
                                .forEach(viewer -> announce(viewer, board.workspaceId(), true));
                    }
                }
            }
            synchronized (this) {
                boardsConfirmed = started;
            }
        } finally {
            synchronized (this) {
                checkingBoards = false;
            }
        }
    }

    private Actor actor() {
        return new Actor(user, authorization, tokenExpiry);
    }

    private boolean current(Subscription subscription) {
        return subscriptions.get(subscription.id()) == subscription;
    }

    private RealtimeSession verify(String bearer, Instant deadline) {
        if (Instant.now().isBefore(deadline)) {
            try {
                var decision = access.verifySession(bearer, deadline);
                if (decision != null) return decision;
            } catch (RuntimeException unavailable) {
                // A failed dependency call cannot authorize an action.
            }
        }
        return new RealtimeSession(503, null, null);
    }

    private RealtimeBoard board(RealtimeTarget target, Actor actor, Instant until) {
        if (target.boardId() == null) return new RealtimeBoard(200, null);
        try {
            var board = access.readBoard(actor.authorization(), target.boardId(), until);
            // Presence needs the workspace that Board verified. Without it the answer is incomplete.
            boolean complete = board != null && (!target.presence() || board.status() != 200 || board.workspaceId() != null);
            return complete ? board : RealtimeBoard.denied(503);
        } catch (RuntimeException unavailable) {
            return RealtimeBoard.denied(503);
        }
    }

    private static boolean allowed(RealtimeSession decision, UUID expected) {
        return decision.status() == 200 && decision.userId() != null
                && (expected == null || expected.equals(decision.userId()))
                && decision.validUntil() != null && Instant.now().isBefore(decision.validUntil());
    }

    private static Instant deadline(Instant expiry, Instant relayDeadline) {
        Instant deadline = Instant.now().plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS);
        if (relayDeadline != null && relayDeadline.isBefore(deadline)) deadline = relayDeadline;
        return expiry.isBefore(deadline) ? expiry : deadline;
    }

    private static Instant tokenExpiry(String bearer) {
        var claims = tokenClaims(bearer);
        if (claims == null) return null;
        var expiry = claims.path("exp");
        try {
            return expiry.isIntegralNumber() && expiry.canConvertToLong() ? Instant.ofEpochSecond(expiry.longValue()) : null;
        } catch (java.time.DateTimeException invalidExpiry) {
            return null;
        }
    }

    static UUID verifiedSubject(String bearer) {
        var claims = tokenClaims(bearer);
        return claims == null ? null : RealtimeTarget.exactUuid(claims.path("sub").textValue());
    }

    private static JsonNode tokenClaims(String bearer) {
        String[] jwt = bearer.split("\\.", -1);
        if (jwt.length != 3 || jwt[1].isEmpty()) return null;
        try {
            var payload = JWT_JSON.readTree(Base64.getUrlDecoder().decode(jwt[1]));
            return payload != null && payload.isObject() ? payload : null;
        } catch (IllegalArgumentException | IOException malformed) {
            return null;
        }
    }

    private static long heartbeatMillis(String interval) {
        if (!interval.matches("[0-9]{1,5}")) throw new IllegalArgumentException();
        long parsed = Long.parseLong(interval);
        if (parsed > 60_000) throw new IllegalArgumentException();
        return parsed;
    }

    private static boolean identifier(String value) {
        return value != null && !value.isEmpty() && value.length() <= MAX_IDENTIFIER_LENGTH;
    }

    synchronized void checkLiveness(Instant now, long monotonic) {
        if (closed || ending) return;
        if (user == null) {
            if (monotonic - lastReceived >= CONNECT_TIMEOUT_NANOS) closeNow(SILENT);
        } else if (!now.isBefore(tokenExpiry)) {
            closeNow(EXPIRED);
        } else if (monotonic - lastReceived >= incomingTimeout) {
            closeNow(SILENT);
        } else if (monotonic - Math.min(sessionConfirmed, boardsConfirmed) >= UNCONFIRMED_NANOS) {
            closeNow(UNAVAILABLE);
        } else if (outgoingInterval > 0 && outbound.isEmpty() && monotonic - lastSent >= outgoingInterval) {
            enqueue(control("\n"));
        }
        if (closed || user == null) return;
        long heartbeat = TimeUnit.MILLISECONDS.toNanos(sessions.heartbeatMillis());
        long clockOffset = monotonic - System.nanoTime();
        // The flags are set before a check can finish. A full pool refuses it, and then the next tick tries again.
        if (!checkingSession && monotonic - lastSessionCheck >= heartbeat / 2) {
            checkingSession = true;
            if (sessions.checkSession(() -> checkSession(clockOffset))) lastSessionCheck = monotonic;
            else checkingSession = false;
        }
        if (subscriptions.values().stream().allMatch(item -> item.target().boardId() == null)) {
            boardsConfirmed = monotonic;
        } else if (!checkingBoards && monotonic - lastBoardCheck >= heartbeat / 2) {
            boolean renewal = monotonic - lastRenewal >= heartbeat;
            checkingBoards = true;
            if (sessions.checkBoards(() -> checkBoards(clockOffset, renewal))) {
                lastBoardCheck = monotonic;
                if (renewal) lastRenewal = monotonic;
            } else {
                checkingBoards = false;
            }
        }
    }

    private void acknowledge(String receipt) {
        if (receipt != null) enqueue(control(receipt(receipt)));
    }

    private synchronized void refuse(int status) {
        sessions.refused();
        reject(status, "STOMP_SUBSCRIPTION_DENIED");
    }

    /** Web clients stop at an ERROR frame but reconnect after a close, so only a final refusal sends the frame. */
    private synchronized void reject(int status, String code) {
        if (ending || closed) return;
        if (status == 429 || status == 503) {
            closeNow(reason(CloseCodes.TRY_AGAIN_LATER, code));
            return;
        }
        end(StompFrame.encode("ERROR", Map.of("message", code, "status", Integer.toString(status)), ""),
                reason(CloseCodes.VIOLATED_POLICY, code));
    }

    private synchronized void finish(String receipt, CloseReason reason) {
        end(receipt == null ? null : receipt(receipt), reason);
    }

    private void end(String outgoing, CloseReason reason) {
        if (ending || closed) return;
        if (outgoing == null) {
            closeNow(reason);
            return;
        }
        ending = true;
        clearSubscriptions();
        clearOutbound(writing);
        enqueue(new Outgoing(outgoing, null, null, reason));
    }

    private static String receipt(String receipt) {
        return StompFrame.encode("RECEIPT", Map.of("receipt-id", receipt), "");
    }

    private static Outgoing control(String text) {
        return new Outgoing(text, null, null, null);
    }

    private boolean enqueue(Outgoing frame) {
        if (outbound.size() >= StompSessions.FRAMES_PER_SOCKET || !sessions.reserve(frame.bytes())) {
            if (frame.subscription() != null) sessions.dropped(1);
            closeNow(SLOW);
            return false;
        }
        outbound.addLast(frame);
        if (!writing) {
            writing = true;
            if (!sessions.execute(this::sendNext)) closeNow(SHUTDOWN);
        }
        return !closed;
    }

    private void sendNext() {
        Outgoing frame;
        synchronized (this) {
            if (closed) return;
            do {
                frame = outbound.peekFirst();
                if (frame == null) {
                    writing = false;
                    return;
                }
                if (frame.subscription() == null || current(frame.subscription())) break;
                removeFirst(true);
            } while (true);
            if (frame.validUntil() != null && !Instant.now().isBefore(frame.validUntil())) {
                closeNow(UNAVAILABLE);
                return;
            }
        }
        Outgoing sending = frame;
        try {
            socket.getAsyncRemote().sendText(sending.text(), result -> sent(sending, result.isOK()));
        } catch (IllegalStateException disconnected) {
            sent(sending, false);
        }
    }

    private synchronized void sent(Outgoing frame, boolean success) {
        if (closed || outbound.peekFirst() != frame) return;
        removeFirst(!success);
        if (!success) {
            closeNow(SLOW);
            return;
        }
        lastSent = System.nanoTime();
        if (frame.subscription() != null) sessions.delivered();
        if (frame.closeAfter() != null) {
            closeNow(frame.closeAfter());
        } else if (outbound.isEmpty()) {
            writing = false;
        } else if (!sessions.execute(this::sendNext)) {
            closeNow(SHUTDOWN);
        }
    }

    private void removeFirst(boolean dropped) {
        var first = outbound.removeFirst();
        sessions.release(first.bytes());
        if (dropped && first.subscription() != null) sessions.dropped(1);
    }

    private void clearOutbound(boolean keepHead) {
        while (outbound.size() > (keepHead ? 1 : 0)) {
            var tail = outbound.removeLast();
            sessions.release(tail.bytes());
            if (tail.subscription() != null) sessions.dropped(1);
        }
    }

    private void clearSubscriptions() {
        sessions.subscriptions(-subscriptions.size());
        subscriptions.values().forEach(item -> announce(item, item.workspace(), false));
        boolean chat = subscriptions.values().stream().anyMatch(item -> item.target().chat());
        subscriptions.clear();
        if (chat) sessions.chatReaderLeft(this);
    }

    void closeNow(CloseReason reason) {
        Session current;
        synchronized (this) {
            if (!clearState()) return;
            current = socket;
        }
        sessions.execute(() -> {
            try {
                current.close(reason);
            } catch (IOException | IllegalStateException ignored) {
                // The transport has already gone away.
            }
        });
    }

    private boolean clearState() {
        if (closed) return false;
        closed = true;
        clearSubscriptions();
        clearOutbound(false);
        sessions.remove(this);
        authorization = null;
        user = null;
        tokenExpiry = null;
        return true;
    }

    @Override
    public synchronized void onClose(Session session, CloseReason reason) {
        clearState();
    }

    @Override
    public void onError(Session session, Throwable failure) {
        closeNow(reason(CloseCodes.UNEXPECTED_CONDITION, "STOMP_CONNECTION_CLOSED"));
    }

    private static CloseReason reason(CloseCodes code, String message) {
        return new CloseReason(code, message);
    }

    record Subscription(String id, String destination, RealtimeTarget target, UUID key, UUID workspace) {}
    private record Actor(UUID user, String authorization, Instant expiry) {}
    private record Outgoing(String text, Subscription subscription, Instant validUntil, CloseReason closeAfter) {
        int bytes() {
            return text.length() * Character.BYTES;
        }
    }
}
