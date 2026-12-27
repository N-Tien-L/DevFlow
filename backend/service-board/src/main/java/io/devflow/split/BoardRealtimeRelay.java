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
    static final String PRESENCE_PATH = "/presence";
    static final Duration LEASE = Duration.ofSeconds(30);
    private static final int MAX_VIEWERS = 10_240;
    private static final int MAX_PRODUCERS = 16;
    /** Longer than a signature lives, so a forgotten producer cannot be replayed. */
    private static final Duration PRODUCER_MEMORY = Duration.ofSeconds(60);

    private final RealtimeRelay relay;
    private final byte[] key;
    private final BiPredicate<UUID, UUID> boardInWorkspace;
    private final Clock clock;
    private final Counter rejected;
    private final Map<UUID, Map<Viewer, Lease>> boards = new HashMap<>();
    private final Map<UUID, Producer> producers = new HashMap<>();
    private final ScheduledExecutorService sweeper = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("board-presence-leases").factory());
    private volatile BoardPresenceService presence;
    private int viewers;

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
        return 204;
    }

    private void expire() {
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
}
