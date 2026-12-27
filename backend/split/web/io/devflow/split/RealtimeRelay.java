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

/** Best-effort owner client for realtime hints. Use from an after-commit callback or outside a transaction. */
public final class RealtimeRelay implements AutoCloseable {
    private static final int QUEUE_CAPACITY = 128;
    private static final int MAX_STREAMS = 16_384;
    private static final Duration REQUEST_TIMEOUT = Duration.ofMillis(2300);
    private final String caller;
    private final URI uri;
    private final byte[] key;
    private final Counter dropped;
    private final ArrayBlockingQueue<Pending> queue;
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
        if (closed || key == null || target == null || payload == null || !target.allows(caller)) {
            dropped.increment();
            return false;
        }
        Producer producer = streams.get(target);
        if (producer == null || producer.sequence == Long.MAX_VALUE) {
            if (producer == null && streams.size() >= MAX_STREAMS) streams.pollFirstEntry();
            producer = new Producer();
            streams.put(target, producer);
        }
        // Count dropped offers as a gap too, so a later hint prompts the affected clients to refetch.
        if (queue.offer(new Pending(target, producer.id, ++producer.sequence, payload))) return true;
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
            try {
                byte[] body = RealtimeRelayBatch.encode(pending.producerId(), pending.sequence(),
                        pending.target(), pending.payload());
                var request = HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT)
                        .header("Content-Type", CONTENT_TYPE).POST(HttpRequest.BodyPublishers.ofByteArray(body));
                RequestSignature.sign(key, caller, "POST", uri.getRawPath(), Instant.now().plusSeconds(SIGNATURE_SECONDS),
                        null, name -> "Content-Type".equalsIgnoreCase(name) ? List.of(CONTENT_TYPE) : List.of(), body)
                        .forEach(request::header);
                if (client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode() != 204) {
                    dropped.increment();
                }
            } catch (IOException | RuntimeException unavailable) {
                dropped.increment();
            } catch (InterruptedException stopped) {
                dropped.increment();
                Thread.currentThread().interrupt();
            }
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

    private record Pending(RealtimeTarget target, UUID producerId, long sequence, Object payload) {}
}
