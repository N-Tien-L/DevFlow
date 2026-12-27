package io.devflow.split.ws;

import io.devflow.split.RealtimeTarget;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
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
    private static final int MAX_SOCKETS = 512;
    private static final int SOCKETS_PER_USER = 8;
    static final int SUBSCRIPTIONS_PER_SOCKET = 20;
    static final int FRAMES_PER_SOCKET = 64;
    static final long HEARTBEAT_MILLIS = 10_000;
    private static final String METRIC = "devflow.split.realtime.";

    private final Map<StompConnection, UUID> sockets = new HashMap<>();
    private final Map<UUID, Integer> perUser = new HashMap<>();
    private final AtomicInteger subscriptions = new AtomicInteger();
    private final Semaphore frameBytes = new Semaphore(32 * 1024 * 1024);
    private final Counter refused;
    private final Counter delivered;
    private final Counter dropped;
    private final Counter rejected;
    private final long heartbeatMillis;
    private final ExecutorService transport = Executors.newVirtualThreadPerTaskExecutor();
    private final ExecutorService decisions = new ThreadPoolExecutor(32, 32, 0, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(8 * MAX_SOCKETS), Thread.ofVirtual().name("stomp-access-", 0).factory());
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("stomp-heartbeats").factory());
    private boolean timerStarted;
    private boolean stopping;

    @Autowired
    StompSessions(ObjectProvider<MeterRegistry> meters, Environment env) {
        this(meters.getIfAvailable(SimpleMeterRegistry::new),
                env.getProperty("devflow.split.stomp-heartbeat-ms", Long.class, HEARTBEAT_MILLIS));
    }

    StompSessions(MeterRegistry meters, long heartbeatMillis) {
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
    }

    synchronized boolean open(StompConnection socket) {
        if (stopping || sockets.size() >= MAX_SOCKETS) return false;
        if (!timerStarted) {
            long tick = Math.min(250, heartbeatMillis / 4);
            timer.scheduleAtFixedRate(this::checkLiveness, tick, tick, TimeUnit.MILLISECONDS);
            timerStarted = true;
        }
        sockets.put(socket, null);
        return true;
    }

    synchronized boolean identify(StompConnection socket, UUID actor) {
        if (stopping || !sockets.containsKey(socket) || sockets.get(socket) != null
                || perUser.getOrDefault(actor, 0) >= SOCKETS_PER_USER) {
            return false;
        }
        sockets.put(socket, actor);
        perUser.merge(actor, 1, Integer::sum);
        return true;
    }

    synchronized void remove(StompConnection socket) {
        UUID actor = sockets.remove(socket);
        if (actor != null) perUser.computeIfPresent(actor, (key, count) -> count == 1 ? null : count - 1);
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

    private void checkLiveness() {
        var now = Instant.now();
        long elapsed = System.nanoTime();
        snapshot().forEach(socket -> socket.checkLiveness(now, elapsed));
    }

    public void invalidate(RealtimeTarget target, int messages) {
        snapshot().forEach(socket -> socket.invalidate(target, messages));
    }

    public void deliver(RealtimeTarget target, List<String> messages, Instant deadline) {
        var payloads = messages.stream().map(Payload::new).toList();
        var checks = new ArrayList<CompletableFuture<Void>>();
        for (var socket : snapshot()) {
            var selected = socket.select(target);
            if (selected.isEmpty()) continue;
            try {
                checks.add(CompletableFuture.runAsync(
                        () -> socket.deliver(target, selected, payloads, deadline), decisions));
            } catch (RejectedExecutionException busy) {
                dropped(selected.size() * payloads.size());
                socket.closeNow(StompConnection.UNAVAILABLE);
            }
        }
        // Depend only on the bounded access checks, never on a transport write.
        CompletableFuture.allOf(checks.toArray(CompletableFuture[]::new)).join();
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
        timer.shutdownNow();
        decisions.shutdown();
        transport.shutdown();
    }
}
