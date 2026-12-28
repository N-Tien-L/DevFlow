package io.devflow.split.ws;

import io.devflow.split.GatewayPresence;
import io.devflow.split.RealtimeTarget;
import io.devflow.split.RealtimeViewer;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.annotation.PreDestroy;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Bounds the in-memory socket state and drives all liveness checks from a single timer. */
@Component
public final class StompSessions {
    /** Signed-in sockets. Those still before CONNECT have their own, smaller pool. */
    private static final int MAX_SOCKETS = 512;
    private static final int MAX_WAITING = 128;
    private static final int WAITING_PER_ADDRESS = 16;
    /** Roomy enough for a class behind one shared address. */
    private static final int SOCKETS_PER_ADDRESS = 128;
    /** A board tab holds two sockets, and lost ones may linger for 20 seconds next to their replacements. */
    private static final int SOCKETS_PER_USER = 16;
    static final int SUBSCRIPTIONS_PER_SOCKET = 20;
    static final int FRAMES_PER_SOCKET = 64;
    static final long HEARTBEAT_MILLIS = 10_000;
    private static final String METRIC = "devflow.split.realtime.";

    private final Map<StompConnection, Place> sockets = new HashMap<>();
    private final Map<UUID, Integer> perUser = new HashMap<>();
    private final Map<String, Integer> perAddress = new HashMap<>();
    private final Map<String, Integer> waitingPerAddress = new HashMap<>();
    private final Map<UUID, RateLimit> subscribeLimits = new HashMap<>();
    private final Map<String, RateLimit> connectLimits = new HashMap<>();
    private final LinkedHashSet<StompConnection> waiting = new LinkedHashSet<>();
    private final ChatStreams chats;
    private final AtomicInteger subscriptions = new AtomicInteger();
    private final Semaphore frameBytes = new Semaphore(32 * 1024 * 1024);
    private final Counter refused;
    private final Counter delivered;
    private final Counter dropped;
    private final Counter rejected;
    private final long heartbeatMillis;
    private final BiConsumer<UUID, RealtimeViewer> presence;
    private final ExecutorService transport = Executors.newVirtualThreadPerTaskExecutor();
    /** Deliveries only. Each has seconds to live, so it must never wait behind the checks of quiet sockets. */
    private final ExecutorService deliveries = pool("stomp-delivery-", 32, 8 * MAX_SOCKETS);
    // A socket has at most one check of each kind, so neither queue can fill up. Slow boards hold up only other board checks.
    private final ExecutorService sessionChecks = pool("stomp-session-check-", 32, MAX_SOCKETS);
    private final ExecutorService boardChecks = pool("stomp-board-check-", 32, MAX_SOCKETS);
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("stomp-heartbeats").factory());
    private boolean timerStarted;
    private boolean stopping;

    @Autowired
    StompSessions(ObjectProvider<MeterRegistry> meters, Environment env, ObjectProvider<GatewayPresence> presence) {
        this(meters.getIfAvailable(SimpleMeterRegistry::new),
                env.getProperty("devflow.split.stomp-heartbeat-ms", Long.class, HEARTBEAT_MILLIS),
                announcer(presence.getIfAvailable()));
    }

    StompSessions(MeterRegistry meters, long heartbeatMillis) {
        this(meters, heartbeatMillis, announcer(null));
    }

    private static ExecutorService pool(String name, int threads, int waiting) {
        return new ThreadPoolExecutor(threads, threads, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(waiting),
                Thread.ofVirtual().name(name, 0).factory());
    }

    private static BiConsumer<UUID, RealtimeViewer> announcer(GatewayPresence presence) {
        return presence == null ? (board, viewer) -> {} : presence::announce;
    }

    private StompSessions(MeterRegistry meters, long heartbeatMillis, BiConsumer<UUID, RealtimeViewer> presence) {
        this.presence = presence;
        if (heartbeatMillis < 10 || heartbeatMillis > HEARTBEAT_MILLIS) {
            throw new IllegalArgumentException("Invalid gateway STOMP heartbeat interval");
        }
        this.heartbeatMillis = heartbeatMillis;
        Gauge.builder(METRIC + "sockets", this, StompSessions::size).register(meters);
        Gauge.builder(METRIC + "subscriptions", subscriptions, AtomicInteger::get).register(meters);
        refused = meters.counter(METRIC + "refused");
        delivered = meters.counter(METRIC + "delivered");
        dropped = meters.counter(METRIC + "dropped");
        rejected = meters.counter(METRIC + "rejected");
        chats = new ChatStreams(this, meters);
    }

    synchronized boolean open(StompConnection socket) {
        String address = network(socket.clientAddress());
        if (stopping || waitingPerAddress.getOrDefault(address, 0) >= WAITING_PER_ADDRESS
                || perAddress.getOrDefault(address, 0) >= SOCKETS_PER_ADDRESS) {
            return false;
        }
        if (waiting.size() >= MAX_WAITING) {
            // A client that means to sign in does so at once, so the oldest socket is the least likely one.
            var oldest = waiting.getFirst();
            remove(oldest);
            // Not from here: closing takes the monitor of that connection, which must come before this one.
            execute(() -> oldest.closeNow(StompConnection.CROWDED));
        }
        if (!timerStarted) {
            long tick = Math.min(250, heartbeatMillis / 4);
            timer.scheduleAtFixedRate(this::checkLiveness, tick, tick, TimeUnit.MILLISECONDS);
            timerStarted = true;
        }
        sockets.put(socket, new Place(address, null));
        waiting.add(socket);
        waitingPerAddress.merge(address, 1, Integer::sum);
        perAddress.merge(address, 1, Integer::sum);
        return true;
    }

    /** Moves a socket from the pool before CONNECT to the signed-in one, or returns the refusal status. */
    synchronized int identify(StompConnection socket, UUID actor) {
        var place = sockets.get(socket);
        if (stopping || place == null || place.actor() != null
                || perUser.getOrDefault(actor, 0) >= SOCKETS_PER_USER) {
            return 429;
        }
        if (sockets.size() - waiting.size() >= MAX_SOCKETS) return 503;
        sockets.put(socket, new Place(place.address(), actor));
        leaveWaiting(socket, place.address());
        perUser.merge(actor, 1, Integer::sum);
        return 200;
    }

    synchronized void remove(StompConnection socket) {
        var place = sockets.remove(socket);
        if (place == null) return;
        decrement(perAddress, place.address());
        if (place.actor() == null) {
            leaveWaiting(socket, place.address());
        } else {
            decrement(perUser, place.actor());
        }
    }

    private void leaveWaiting(StompConnection socket, String address) {
        waiting.remove(socket);
        decrement(waitingPerAddress, address);
    }

    private static <K> void decrement(Map<K, Integer> counts, K key) {
        counts.computeIfPresent(key, (same, count) -> count == 1 ? null : count - 1);
    }

    /** Every SUBSCRIBE and chat question costs calls to other services, so all sockets of a user share one budget. */
    synchronized boolean maySubscribe(UUID actor, long now) {
        return subscribeLimits.computeIfAbsent(actor, key -> new RateLimit(60, 2)).take(now);
    }

    /** Every CONNECT costs an Auth call. The limit leaves room for many clients behind one shared address. */
    synchronized boolean mayConnect(String address, long now) {
        return connectLimits.computeIfAbsent(network(address), key -> new RateLimit(120, 10)).take(now);
    }

    private synchronized void forgetFullLimits(long now) {
        connectLimits.values().removeIf(limit -> limit.full(now));
        subscribeLimits.values().removeIf(limit -> limit.full(now));
    }

    /** One IPv6 client usually owns a whole /64. Only literals are parsed, so this never asks DNS. */
    private static String network(String address) {
        String literal = address.split("%", 2)[0];
        if (literal.indexOf(':') < 0 || !literal.matches("[0-9a-fA-F:][0-9a-fA-F:.]*")) return address;
        try {
            byte[] bytes = InetAddress.getByName(literal).getAddress();
            if (bytes.length == 16) Arrays.fill(bytes, 8, 16, (byte) 0);
            return InetAddress.getByAddress(bytes).getHostAddress();
        } catch (UnknownHostException malformed) {
            return address;
        }
    }

    ChatStreams chats() {
        return chats;
    }

    /** For the relay: one frame of a chat answer. Returns the HTTP status for AI. */
    public int relayChat(UUID stream, long sequence, UUID recipient, String message, Instant deadline) {
        return chats.receive(stream, sequence, recipient, message, deadline);
    }

    /** Only queues, because the connection calls it under its monitor. */
    void chatReaderLeft(StompConnection socket) {
        execute(() -> chats.readerLeft(socket));
    }

    private record Place(String address, UUID actor) {
    }

    private synchronized int size() {
        return sockets.size();
    }

    private synchronized List<StompConnection> snapshot() {
        return new ArrayList<>(sockets.keySet());
    }

    long heartbeatMillis() {
        return heartbeatMillis;
    }

    boolean reserve(int bytes) {
        return frameBytes.tryAcquire(bytes);
    }

    void release(int bytes) {
        frameBytes.release(bytes);
    }

    void subscriptions(int delta) {
        subscriptions.addAndGet(delta);
    }

    void refused() {
        refused.increment();
    }

    void delivered() {
        delivered.increment();
    }

    void dropped(int count) {
        dropped.increment(count);
    }

    public void rejectedRelay() {
        rejected.increment();
    }

    boolean execute(Runnable work) {
        try {
            transport.execute(work);
            return true;
        } catch (RejectedExecutionException stopping) {
            return false;
        }
    }

    /** Only queues, so a connection may call it under its monitor to keep its joins and leaves in order. */
    void announce(UUID board, RealtimeViewer viewer) {
        presence.accept(board, viewer);
    }

    /** Asks Auth about a quiet socket. False means that no check can start now. */
    boolean checkSession(Runnable check) {
        return start(sessionChecks, check);
    }

    /** Asks Board about the subscriptions of a quiet socket. */
    boolean checkBoards(Runnable check) {
        return start(boardChecks, check);
    }

    private static boolean start(ExecutorService pool, Runnable check) {
        try {
            pool.execute(check);
            return true;
        } catch (RejectedExecutionException busy) {
            return false;
        }
    }

    private void checkLiveness() {
        var now = Instant.now();
        long elapsed = System.nanoTime();
        forgetFullLimits(elapsed);
        snapshot().forEach(socket -> socket.checkLiveness(now, elapsed));
        chats.checkLiveness(elapsed);
    }

    public void invalidate(RealtimeTarget target, int messages) {
        snapshot().forEach(socket -> socket.invalidate(target, messages));
    }

    /** Sends a frame that the gateway wrote itself to every reader of a user queue. */
    void say(RealtimeTarget target, String message) {
        say(target, message, () -> true);
    }

    /** {@code wanted} as in {@link #deliver(RealtimeTarget, List, Instant, BooleanSupplier)}. */
    void say(RealtimeTarget target, String message, BooleanSupplier wanted) {
        var payload = new Payload(message);
        snapshot().forEach(socket -> socket.say(target, payload, wanted));
    }

    /** False only for a chat frame that a reader did not get because nobody could confirm the reader's session. */
    public boolean deliver(RealtimeTarget target, List<String> messages, Instant deadline) {
        return deliver(target, messages, deadline, () -> true);
    }

    /** {@code wanted} is asked again on every socket after its access check, right before the messages are queued. */
    boolean deliver(RealtimeTarget target, List<String> messages, Instant deadline, BooleanSupplier wanted) {
        var payloads = messages.stream().map(Payload::new).toList();
        var checks = new ArrayList<CompletableFuture<Boolean>>();
        for (var socket : snapshot()) {
            var selected = socket.select(target);
            if (selected.isEmpty()) continue;
            try {
                checks.add(CompletableFuture.supplyAsync(
                        () -> socket.deliver(target, selected, payloads, deadline, wanted), deliveries));
            } catch (RejectedExecutionException busy) {
                dropped(selected.size() * payloads.size());
                if (target.chat()) checks.add(CompletableFuture.completedFuture(false));
                else socket.closeNow(StompConnection.UNAVAILABLE);
            }
        }
        // Depend only on the bounded access checks, never on a transport write.
        CompletableFuture.allOf(checks.toArray(CompletableFuture[]::new)).join();
        return checks.stream().allMatch(CompletableFuture::join);
    }

    record Payload(String json, String length) {
        Payload(String json) {
            this(json, Integer.toString(json.getBytes(StandardCharsets.UTF_8).length));
        }
    }

    @EventListener
    void closeBeforeWebServer(ContextClosedEvent event) {
        // The separate management server publishes its events into the application context too.
        ApplicationContext context = event.getApplicationContext();
        if (context.getParent() == null) close();
    }

    @PreDestroy
    public void close() {
        List<StompConnection> remaining;
        synchronized (this) {
            if (stopping) return;
            stopping = true;
            remaining = snapshot();
        }
        remaining.forEach(socket -> socket.closeNow(StompConnection.SHUTDOWN));
        chats.close();
        timer.shutdownNow();
        deliveries.shutdown();
        sessionChecks.shutdown();
        boardChecks.shutdown();
        transport.shutdown();
    }
}
