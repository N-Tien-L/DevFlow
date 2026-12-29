package io.devflow.notification.internal;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/** Bounded per-user token buckets for the single-instance deployment. */
@Component
public class NotificationRateLimiter {
    enum Quota { GENERAL, MUTATION, PREVIEW, WEBHOOK_MANAGE, WEBHOOK_TEST }
    private record Key(UUID user, Quota quota) {}

    private final Map<Key, State> buckets = new ConcurrentHashMap<>();
    private final NotificationProperties properties;
    private long requests;
    public NotificationRateLimiter(NotificationProperties properties) { this.properties = properties; }

    public void check(UUID userId) {
        check(userId, Quota.GENERAL);
    }

    synchronized void check(UUID userId, Quota quota) {
        Key key = new Key(userId, quota);
        int capacity = switch (quota) {
            case GENERAL -> properties.getRateLimitPerMinute();
            case MUTATION -> 20;
            case PREVIEW -> 10;
            // T-063: workspace webhook administration and the Test button have their own buckets, so a
            // programme of settings edits cannot exhaust the webhook quota (and vice versa).
            case WEBHOOK_MANAGE -> properties.getWebhookManagePerMinute();
            case WEBHOOK_TEST -> properties.getWebhookTestPerMinute();
        };
        long now = System.nanoTime();
        if (++requests % 256 == 0 || buckets.size() >= 10000) {
            buckets.entrySet().removeIf(entry -> now - entry.getValue().lastAccess > Duration.ofMinutes(2).toNanos());
        }
        if (!buckets.containsKey(key) && buckets.size() >= 10000) {
            throw new NotificationException(429, "Notification rate limit reached.", 60L);
        }
        State state = buckets.computeIfAbsent(key, ignored -> new State(Bucket.builder().addLimit(
                Bandwidth.builder().capacity(capacity)
                        .refillGreedy(capacity, Duration.ofMinutes(1)).build()).build()));
        state.lastAccess = now;
        var probe = state.bucket.tryConsumeAndReturnRemaining(1);
        if (!probe.isConsumed()) {
            long seconds = Math.max(1, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()) + 1);
            throw new NotificationException(429, "Notification rate limit reached.", seconds);
        }
    }
    private static class State {
        private final Bucket bucket;
        private long lastAccess;
        State(Bucket bucket) { this.bucket = bucket; }
    }
}
