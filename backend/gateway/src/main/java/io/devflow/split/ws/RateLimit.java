package io.devflow.split.ws;

import java.util.concurrent.TimeUnit;

/** A token bucket on {@code System.nanoTime()}. The owner guards it with its own monitor. */
final class RateLimit {
    private final int burst;
    private final double perNano;
    private double tokens;
    private long updated;

    RateLimit(int burst, double perSecond) {
        this.burst = burst;
        this.perNano = perSecond / TimeUnit.SECONDS.toNanos(1);
        this.tokens = burst;
    }

    boolean take(long now) {
        tokens = available(now);
        updated = now;
        if (tokens < 1) return false;
        tokens--;
        return true;
    }

    /** True when nothing would be forgotten by dropping this limit. */
    boolean full(long now) {
        return available(now) >= burst;
    }

    private double available(long now) {
        // A full bucket has no meaningful last update, and nanoTime may be negative.
        return tokens >= burst ? burst : Math.min(burst, tokens + Math.max(0, now - updated) * perNano);
    }
}
