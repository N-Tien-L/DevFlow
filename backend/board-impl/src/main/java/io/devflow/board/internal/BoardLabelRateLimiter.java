package io.devflow.board.internal;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Per-actor budgets for label traffic. Reads use a generous budget, mutations a strict one, so a
 * board that is being polled cannot starve its own writes and a mutation burst cannot hide behind
 * cheap reads (T-053 design D3 / security).
 */
@Component
public class BoardLabelRateLimiter {

    private final Map<UUID, BucketState> readBuckets = new ConcurrentHashMap<>();
    private final Map<UUID, BucketState> writeBuckets = new ConcurrentHashMap<>();
    private final long readCapacity;
    private final Duration readRefill;
    private final long writeCapacity;
    private final Duration writeRefill;
    private final AtomicLong requests = new AtomicLong();

    public BoardLabelRateLimiter(
            @Value("${devflow.board.labels.read-capacity:300}") long readCapacity,
            @Value("${devflow.board.labels.read-refill-seconds:60}") long readRefillSeconds,
            @Value("${devflow.board.labels.write-capacity:60}") long writeCapacity,
            @Value("${devflow.board.labels.write-refill-seconds:60}") long writeRefillSeconds) {
        if (readCapacity < 1 || readRefillSeconds < 1 || writeCapacity < 1 || writeRefillSeconds < 1) {
            throw new IllegalArgumentException("Board label rate limit settings must be positive");
        }
        this.readCapacity = readCapacity;
        this.readRefill = Duration.ofSeconds(readRefillSeconds);
        this.writeCapacity = writeCapacity;
        this.writeRefill = Duration.ofSeconds(writeRefillSeconds);
    }

    public void checkRead(UUID actorId) {
        check(readBuckets, actorId, readCapacity, readRefill);
    }

    public void checkWrite(UUID actorId) {
        check(writeBuckets, actorId, writeCapacity, writeRefill);
    }

    private void check(Map<UUID, BucketState> buckets, UUID actorId, long capacity, Duration refill) {
        long now = System.nanoTime();
        BucketState state = buckets.computeIfAbsent(actorId, ignored -> new BucketState(newBucket(capacity, refill), now));
        state.lastAccessNanos = now;
        if (requests.incrementAndGet() % 256 == 0) {
            evictIdleBuckets(now);
        }

        ConsumptionProbe probe = state.bucket.tryConsumeAndReturnRemaining(1);
        if (!probe.isConsumed()) {
            long retryAfter = Math.max(1, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()));
            throw BoardApiException.rateLimited(retryAfter);
        }
    }

    private static Bucket newBucket(long capacity, Duration refill) {
        Bandwidth limit = Bandwidth.builder()
                .capacity(capacity)
                .refillIntervally(capacity, refill)
                .build();
        return Bucket.builder().addLimit(limit).build();
    }

    private void evictIdleBuckets(long nowNanos) {
        long readThreshold = readRefill.multipliedBy(2).toNanos();
        long writeThreshold = writeRefill.multipliedBy(2).toNanos();
        readBuckets.entrySet().removeIf(entry -> nowNanos - entry.getValue().lastAccessNanos > readThreshold);
        writeBuckets.entrySet().removeIf(entry -> nowNanos - entry.getValue().lastAccessNanos > writeThreshold);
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