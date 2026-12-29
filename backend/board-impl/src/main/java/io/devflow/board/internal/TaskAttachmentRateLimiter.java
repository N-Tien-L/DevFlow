package io.devflow.board.internal;

import io.devflow.board.internal.storage.StorageProperties;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/** Per-actor token bucket for task attachment mutations and presigned downloads (T-067). */
@Component
public class TaskAttachmentRateLimiter {

    private final Map<UUID, BucketState> mutationBuckets = new ConcurrentHashMap<>();
    private final Map<UUID, BucketState> downloadBuckets = new ConcurrentHashMap<>();
    private final long mutationCapacity;
    private final long downloadCapacity;
    private final Duration refillDuration;
    private final AtomicLong requests = new AtomicLong();

    public TaskAttachmentRateLimiter(StorageProperties properties) {
        long capacity = Math.max(1L, properties.getRateLimit().getCapacity());
        long refillSeconds = Math.max(1L, properties.getRateLimit().getRefillSeconds());
        this.mutationCapacity = capacity;
        this.downloadCapacity = Math.max(capacity, capacity * 2L);
        this.refillDuration = Duration.ofSeconds(refillSeconds);
    }

    public void checkMutation(UUID actorId) {
        consume(mutationBuckets, actorId, mutationCapacity);
    }

    public void checkDownload(UUID actorId) {
        consume(downloadBuckets, actorId, downloadCapacity);
    }

    private void consume(Map<UUID, BucketState> store, UUID actorId, long capacity) {
        long now = System.nanoTime();
        BucketState state = store.computeIfAbsent(actorId, ignored -> new BucketState(newBucket(capacity), now));
        state.lastAccessNanos = now;
        if (requests.incrementAndGet() % 256 == 0) {
            evictIdle(store, now);
        }
        ConsumptionProbe probe = state.bucket.tryConsumeAndReturnRemaining(1);
        if (!probe.isConsumed()) {
            long retryAfter = Math.max(1L, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()));
            throw BoardApiException.rateLimited(retryAfter);
        }
    }

    private Bucket newBucket(long capacity) {
        Bandwidth limit = Bandwidth.builder()
                .capacity(capacity)
                .refillIntervally(capacity, refillDuration)
                .build();
        return Bucket.builder().addLimit(limit).build();
    }

    private void evictIdle(Map<UUID, BucketState> store, long nowNanos) {
        long idleThreshold = refillDuration.multipliedBy(2).toNanos();
        store.entrySet().removeIf(entry -> nowNanos - entry.getValue().lastAccessNanos > idleThreshold);
    }

    private static final class BucketState {
        private final Bucket bucket;
        private volatile long lastAccessNanos;

        private BucketState(Bucket bucket, long lastAccessNanos) {
            this.bucket = bucket;
            this.lastAccessNanos = lastAccessNanos;
        }
    }
}
