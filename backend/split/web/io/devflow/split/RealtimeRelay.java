package io.devflow.split;

import static io.devflow.split.RealtimeRelayBatch.CONTENT_TYPE;
import static io.devflow.split.RealtimeRelayBatch.PATH;
import static io.devflow.split.RealtimeRelayBatch.SIGNATURE_SECONDS;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Best-effort owner client for realtime hints. Use from an after-commit callback or outside a transaction. */
public final class RealtimeRelay implements AutoCloseable {
    private static final int QUEUE_CAPACITY = 128;
    private static final int MAX_STREAMS = 16_384;
    private static final Duration REQUEST_TIMEOUT = Duration.ofMillis(2300);
    /** The recipient was checked before the offer. A message that waited longer may be for somebody who has left. */
    private static final Duration MAX_WAIT = Duration.ofSeconds(10);
    /** Stream frames on their way at once. The gateway takes 16 calls over all services. */
    private static final int MAX_SENDING = 8;
    private final String caller;
    private final URI uri;
    private final byte[] key;
    private final Counter dropped;
    private final Duration maxWait;
    private final ArrayBlockingQueue<Pending> queue;
    private final Semaphore sending = new Semaphore(MAX_SENDING, true);
    private final LinkedHashMap<RealtimeTarget, Producer> streams = new LinkedHashMap<>(16, 0.75f, true);
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofMillis(300)).build();
    private final Thread worker;
    private boolean closed;

    public RealtimeRelay(String caller, MeterRegistry meters) {
        this(caller, URI.create("http://gateway:8083" + PATH), SplitRuntimeEndpoints.loadInternalHmacKey(), meters);
    }

    RealtimeRelay(String caller, URI uri, byte[] key, MeterRegistry meters) {
        this(caller, uri, key, meters, QUEUE_CAPACITY);
    }

    RealtimeRelay(String caller, URI uri, byte[] key, MeterRegistry meters, int capacity) {
        this(caller, uri, key, meters, capacity, MAX_WAIT);
    }

    RealtimeRelay(String caller, URI uri, byte[] key, MeterRegistry meters, int capacity, Duration maxWait) {
        this.maxWait = maxWait;
        this.caller = Objects.requireNonNull(caller);
        queue = new ArrayBlockingQueue<>(capacity);
        this.uri = uri;
        this.key = key;
        dropped = meters.counter("devflow.split.realtime.sender.dropped");
        worker = Thread.ofVirtual().name("realtime-relay").start(this::drain);
    }

    /**
     * Offers an immutable payload without waiting for the gateway or serializing on the caller's thread.
     * Never call this inside a database transaction. A true return means queued for an attempt.
     * Pass the recipient UUID for the notification queue and null for a board destination.
     */
    public synchronized boolean publish(String destination, UUID recipient, Object payload) {
        var target = RealtimeTarget.parse(destination, recipient);
        Producer producer = producer(target, payload);
        if (producer == null) return false;
        // Count dropped offers as a gap too, so a later hint prompts the affected clients to refetch.
        return offer(new Pending(target, producer, ++producer.sequence, payload, null, System.nanoTime()));
    }

    /**
     * Offers a complete state, such as a presence snapshot. Unlike a hint it makes the one before it obsolete, so a
     * lost state is no gap: the caller sends the newest one again. Wait for the outcome before the next offer to the
     * same destination. The outcome comes on the sender's thread, once, and never after a false return.
     */
    public synchronized boolean publishState(String destination, Object payload, Consumer<Boolean> outcome) {
        var target = RealtimeTarget.parse(destination, null);
        Producer producer = producer(target, payload);
        return producer != null && offer(new Pending(target, producer, producer.sequence + 1, payload, outcome, System.nanoTime()));
    }

    /**
     * Sends one frame of a stream on the caller's thread and waits until the gateway has taken it, so frames keep their
     * order and a slow gateway slows the stream down. The first {@code sequence} of a stream is 1. A frame is never sent
     * twice: after false nobody knows whether it arrived, and the caller must end the stream.
     */
    public boolean send(UUID stream, long sequence, String destination, UUID recipient, Object payload)
            throws InterruptedException {
        var target = RealtimeTarget.parse(destination, recipient);
        boolean taken = false;
        if (key != null && target != null && target.allows(caller)
                && sending.tryAcquire(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
            try {
                taken = post(stream, sequence, target, payload) == 204;
            } catch (IOException | RuntimeException unavailable) {
                // Counted below.
            } finally {
                sending.release();
            }
        }
        if (!taken) dropped.increment();
        return taken;
    }

    /** Null when this service may not send the message. */
    private Producer producer(RealtimeTarget target, Object payload) {
        if (closed || key == null || target == null || payload == null || !target.allows(caller)) {
            dropped.increment();
            return null;
        }
        Producer producer = streams.get(target);
        if (producer == null || producer.sequence == Long.MAX_VALUE) {
            if (producer == null && streams.size() >= MAX_STREAMS) streams.pollFirstEntry();
            producer = new Producer();
            streams.put(target, producer);
        }
        return producer;
    }

    private boolean offer(Pending pending) {
        if (queue.offer(pending)) return true;
        dropped.increment();
        return false;
    }

    private void drain() {
        while (!Thread.currentThread().isInterrupted()) {
            Pending pending;
            try {
                pending = queue.take();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            }
            int status = 0;
            try {
                // Only a message for one person carries content; the gateway checks the readers of a board again anyway.
                if (pending.target().recipientUserId() == null
                        || System.nanoTime() - pending.offered() <= maxWait.toNanos()) {
                    status = post(pending.producer().id, pending.sequence(), pending.target(), pending.payload());
                }
            } catch (IOException | RuntimeException unavailable) {
                // Counted below.
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
            if (status != 204) dropped.increment();
            if (pending.outcome() != null) settle(pending, status);
        }
    }

    private int post(UUID producer, long sequence, RealtimeTarget target, Object payload)
            throws IOException, InterruptedException {
        byte[] body = RealtimeRelayBatch.encode(producer, sequence, target, payload);
        var request = HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT)
                .header("Content-Type", CONTENT_TYPE).POST(HttpRequest.BodyPublishers.ofByteArray(body));
        RequestSignature.sign(key, caller, "POST", uri.getRawPath(), Instant.now().plusSeconds(SIGNATURE_SECONDS),
                null, name -> "Content-Type".equalsIgnoreCase(name) ? List.of(CONTENT_TYPE) : List.of(), body)
                .forEach(request::header);
        return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private void settle(Pending state, int status) {
        synchronized (this) {
            // After 409 the gateway has seen this number, probably with an answer that got lost.
            if (status == 204 || status == 409) state.producer().sequence = state.sequence();
        }
        try {
            state.outcome().accept(status == 204);
        } catch (RuntimeException failed) {
            // The sender must survive its callers.
            dropped.increment();
        }
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        streams.clear();
        worker.interrupt();
        var abandoned = new ArrayList<Pending>();
        dropped.increment(queue.drainTo(abandoned));
        client.shutdownNow();
    }

    private static final class Producer {
        final UUID id = UUID.randomUUID();
        long sequence;
    }

    private record Pending(RealtimeTarget target, Producer producer, long sequence, Object payload,
                           Consumer<Boolean> outcome, long offered) {}
}
