package io.devflow.split;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.devflow.board.api.BoardMutationMessage;
import io.devflow.board.api.BoardPresenceResponse;
import io.devflow.board.internal.BoardPresenceService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;

/**
 * Board's side of the realtime relay. Hints and presence snapshots go out to the gateway, verified viewers come in.
 *
 * <p>The gateway repeats every viewer while its access check passes. Each repeat renews a lease, so viewers of a lost
 * gateway disappear when their lease ends. {@link BoardPresenceService} keeps the state that REST reads.
 */
final class BoardRealtimeRelay
        implements BoardMutationHintSink, ApplicationListener<ApplicationReadyEvent>, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(BoardRealtimeRelay.class);
    static final String PRESENCE_PATH = "/presence";
    static final Duration LEASE = Duration.ofSeconds(30);
    private static final int MAX_VIEWERS = 10_240;
    /** Snapshots waiting in the sender at once, over all boards. The rest of its queue stays free for card hints. */
    private static final int MAX_SENDING = 32;
    private static final Duration SNAPSHOT_RETRY = Duration.ofSeconds(5);
    /** Sequences live longer than a signature, so a forgotten producer cannot be replayed. It has one per board. */
    private static final Duration PRODUCER_MEMORY = Duration.ofSeconds(60);

    private final RealtimeRelay relay;
    private final byte[] key;
    private final BiPredicate<UUID, UUID> boardInWorkspace;
    private final Clock clock;
    private final Counter rejected;
    private final Map<UUID, Map<Viewer, Lease>> boards = new HashMap<>();
    private final Map<UUID, Producer> producers = new HashMap<>();
    /** Boards whose latest snapshot the gateway has not confirmed yet. */
    private final Map<UUID, Snapshot> snapshots = new HashMap<>();
    private final ScheduledExecutorService sweeper = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("board-presence-leases").factory());
    private volatile BoardPresenceService presence;
    private int viewers;
    private int sending;

    /** {@code boardInWorkspace} takes the workspace and the board. */
    BoardRealtimeRelay(RealtimeRelay relay, byte[] key, BiPredicate<UUID, UUID> boardInWorkspace, MeterRegistry meters,
            Clock clock) {
        this.relay = relay;
        this.key = key;
        this.boardInWorkspace = boardInWorkspace;
        this.clock = clock;
        rejected = meters.counter("devflow.split.realtime.presence.rejected");
        Gauge.builder("devflow.split.realtime.presence.viewers", this, BoardRealtimeRelay::viewers).register(meters);
        sweeper.scheduleWithFixedDelay(this::expire, 1, 1, TimeUnit.SECONDS);
    }

    /** Called after commit. It only queues, so the gateway can neither fail nor delay the write. */
    @Override
    public void publish(BoardMutationMessage message) {
        relay.publish(RealtimeTarget.board(message.boardId()).destination(), null, message);
    }

    /** Until the context is ready, viewers get 503 and the gateway repeats them with the next renewal. */
    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        presence = event.getApplicationContext().getBean(BoardPresenceService.class);
    }

    void register(HttpServer server) {
        server.createContext(PRESENCE_PATH, exchange -> {
            try (exchange) {
                int status;
                try {
                    status = receive(exchange);
                } catch (RuntimeException unavailable) {
                    status = 503;
                }
                if (status != 204) rejected.increment();
                exchange.sendResponseHeaders(status, -1);
            }
        });
    }

    private int receive(HttpExchange exchange) throws IOException {
        var uri = exchange.getRequestURI();
        if (!PRESENCE_PATH.equals(uri.getRawPath()) || uri.getRawQuery() != null) return 404;
        if (!"POST".equals(exchange.getRequestMethod())) return 405;
        byte[] body = exchange.getRequestBody().readNBytes(RealtimeRelayBatch.MAX_BYTES + 1);
        if (body.length > RealtimeRelayBatch.MAX_BYTES) return 413;
        if (key == null || RealtimeRelayBatch.deadline(name -> headers(exchange, name)) == null
                || !RequestSignature.verify(key, "gateway", "POST", PRESENCE_PATH, name -> headers(exchange, name), body)) {
            return 403;
        }
        RealtimeRelayBatch batch;
        try {
            batch = RealtimeRelayBatch.decode(body);
        } catch (IOException malformed) {
            return 400;
        }
        if (batch == null) return 400;
        if (!batch.target().allows("gateway")) return 403;
        var changes = new ArrayList<RealtimeViewer>();
        for (String message : batch.messages()) {
            var viewer = RealtimeViewer.parse(message);
            if (viewer == null) return 400;
            changes.add(viewer);
        }
        if (presence == null) return 503;
        UUID board = batch.target().boardId();
        for (var viewer : changes) {
            // Board's own row decides which workspace the board is in. A disagreement is never trusted.
            if (viewer.present() && !boardInWorkspace.test(viewer.workspaceId(), board)) return 403;
        }
        return apply(batch, changes);
    }

    private static List<String> headers(HttpExchange exchange, String name) {
        return exchange.getRequestHeaders().getOrDefault(name, List.of());
    }

    private synchronized int apply(RealtimeRelayBatch batch, List<RealtimeViewer> changes) {
        Instant now = clock.instant();
        var producer = producers.get(batch.producerId());
        if (producer != null && batch.sequence() <= producer.sequence()) return 409;
        UUID board = batch.target().boardId();
        var known = boards.getOrDefault(board, Map.of());
        long joining = changes.stream().filter(change -> change.present()
                && !known.containsKey(new Viewer(change.connectionId(), change.subscriptionId()))).count();
        // Renewals and leaves still pass when the table is full.
        if (producer == null && producers.size() >= MAX_VIEWERS || viewers + joining > MAX_VIEWERS) return 503;
        producers.put(batch.producerId(), new Producer(batch.sequence(), now));

        var leases = boards.computeIfAbsent(board, id -> new HashMap<>());
        var before = users(leases);
        for (var change : changes) {
            var viewer = new Viewer(change.connectionId(), change.subscriptionId());
            Instant until = now.plus(LEASE);
            if (change.expiresAt().isBefore(until)) until = change.expiresAt();
            if (!change.present() || !until.isAfter(now)) {
                leave(leases, viewer);
                continue;
            }
            if (leases.put(viewer, new Lease(change.userId(), until)) == null) viewers++;
            presence.registerSubscription(board, change.workspaceId(), change.userId(),
                    viewer.connection().toString(), viewer.subscription().toString(), until);
        }
        announceChange(board, before);
        return 204;
    }

    private void expire() {
        try {
            expireLeases();
        } catch (RuntimeException failed) {
            // An escaping exception would cancel the sweep for good.
            log.warn("Board presence sweep failed exceptionType={}", failed.getClass().getSimpleName());
        }
    }

    private synchronized void expireLeases() {
        Instant now = clock.instant();
        producers.values().removeIf(producer -> producer.lastSeen().plus(PRODUCER_MEMORY).isBefore(now));
        for (var entry : List.copyOf(boards.entrySet())) {
            var leases = entry.getValue();
            var before = users(leases);
            for (var lease : List.copyOf(leases.entrySet())) {
                if (!lease.getValue().until().isAfter(now)) leave(leases, lease.getKey());
            }
            announceChange(entry.getKey(), before);
        }
        for (var entry : List.copyOf(snapshots.entrySet())) send(entry.getKey(), entry.getValue());
    }

    private void leave(Map<Viewer, Lease> leases, Viewer viewer) {
        if (leases.remove(viewer) == null) return;
        viewers--;
        presence.unregisterSubscription(viewer.connection().toString(), viewer.subscription().toString());
    }

    /** At most one frame per change of the visible users. Renewals and further tabs of a user are silent, as in the monolith. */
    private void announceChange(UUID board, List<UUID> before) {
        var leases = boards.get(board);
        var after = users(leases);
        if (leases.isEmpty()) boards.remove(board);
        if (after.equals(before)) return;
        var snapshot = snapshots.computeIfAbsent(board, id -> new Snapshot());
        snapshot.outdated = true;
        send(board, snapshot);
    }

    /** One snapshot per board is on its way. Changes in the meantime are sent together, with the latest viewers. */
    private void send(UUID board, Snapshot snapshot) {
        Instant now = clock.instant();
        if (!snapshot.outdated || snapshot.sending || sending >= MAX_SENDING || now.isBefore(snapshot.retryAt)) return;
        var users = viewers(board);
        snapshot.sending = relay.publishState(RealtimeTarget.presence(board).destination(),
                new BoardPresenceResponse(board, users, users.size(), now), delivered -> sent(board, snapshot, delivered));
        if (snapshot.sending) {
            snapshot.outdated = false;
            sending++;
        } else if (users.isEmpty()) {
            snapshots.remove(board);
        }
    }

    private synchronized void sent(UUID board, Snapshot snapshot, boolean delivered) {
        snapshot.sending = false;
        sending--;
        if (!delivered) {
            snapshot.outdated = true;
            snapshot.retryAt = clock.instant().plus(SNAPSHOT_RETRY);
        }
        // Nobody is left to see a snapshot of an empty board.
        if (!snapshot.outdated || !delivered && !boards.containsKey(board)) snapshots.remove(board);
        else send(board, snapshot);
    }

    /** The users that the gateway currently reports for a board. */
    synchronized List<UUID> viewers(UUID board) {
        return users(boards.getOrDefault(board, Map.of()));
    }

    private static List<UUID> users(Map<Viewer, Lease> leases) {
        return leases.values().stream().map(Lease::user).distinct().sorted().toList();
    }

    private synchronized int viewers() {
        return viewers;
    }

    @Override
    public void close() {
        sweeper.shutdownNow();
        relay.close();
    }

    private record Viewer(UUID connection, UUID subscription) {}
    private record Lease(UUID user, Instant until) {}
    private record Producer(long sequence, Instant lastSeen) {}

    private static final class Snapshot {
        private boolean outdated;
        private boolean sending;
        private Instant retryAt = Instant.MIN;
    }
}
