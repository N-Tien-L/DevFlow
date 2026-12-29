package io.devflow.notification.internal;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.hc.client5.http.DnsResolver;

/**
 * Validating, deadline-bounded DNS resolver used by the pinned {@code httpclient5} transport (design D6).
 *
 * <p>Mirrors {@code gitci-impl/.../GitHubActionsReadClient.PublicDns} without importing it: every lookup
 * runs on a bounded pool of platform threads, waits at most the attempt deadline, and validates
 * <strong>every</strong> returned address with {@link ChatWebhookAddressPolicy}. The validated array is
 * handed back to the connection manager, which does not resolve a second time, so a DNS answer that
 * changes after validation (rebinding) cannot redirect the connection. Failures throw a bare
 * {@link UnknownHostException} that never carries the host name or URL.
 */
class ChatWebhookDnsResolver implements DnsResolver, AutoCloseable {
    static final String THREAD_PREFIX = "notification-webhook-dns";

    /** Performs the raw lookup; production is {@link InetAddress#getAllByName}. */
    @FunctionalInterface
    interface Lookup {
        InetAddress[] lookup(String host) throws UnknownHostException;
    }

    private final ThreadPoolExecutor pool;
    private final long defaultTimeoutNanos;
    private final Lookup lookup;
    private final ThreadLocal<Long> deadline = new ThreadLocal<>();
    private final AtomicBoolean closed = new AtomicBoolean();

    ChatWebhookDnsResolver(int slots, Duration timeout) {
        this(slots, timeout, InetAddress::getAllByName);
    }

    ChatWebhookDnsResolver(int slots, Duration timeout, Lookup lookup) {
        this.defaultTimeoutNanos = timeout.toNanos();
        this.lookup = lookup;
        this.pool = new ThreadPoolExecutor(0, Math.max(1, slots), 30, TimeUnit.SECONDS,
                new SynchronousQueue<>(), task -> {
                    Thread thread = new Thread(task, THREAD_PREFIX);
                    thread.setDaemon(true);
                    return thread;
                });
    }

    /** Binds the current attempt deadline (a {@link System#nanoTime()} value) to this thread. */
    void setDeadline(long deadlineNanos) {
        deadline.set(deadlineNanos);
    }

    void clearDeadline() {
        deadline.remove();
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        if (host == null || host.isBlank() || closed.get()) {
            throw new UnknownHostException();
        }
        long remaining = remainingNanos();
        if (remaining <= 0) {
            throw new UnknownHostException();
        }
        try {
            var pending = pool.submit(() -> lookup.lookup(host));
            try {
                InetAddress[] addresses = pending.get(remaining, TimeUnit.NANOSECONDS);
                if (addresses == null || addresses.length == 0) {
                    throw new UnknownHostException();
                }
                // All-addresses-must-pass: a mixed answer is a hostile answer.
                for (InetAddress address : addresses) {
                    if (!ChatWebhookAddressPolicy.isPublic(address)) {
                        throw new UnknownHostException();
                    }
                }
                return addresses.clone();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new UnknownHostException();
            } catch (ExecutionException ex) {
                throw new UnknownHostException();
            } catch (TimeoutException ex) {
                throw new UnknownHostException();
            } finally {
                if (!pending.isDone()) {
                    pending.cancel(true);
                }
            }
        } catch (RejectedExecutionException ex) {
            throw new UnknownHostException();
        }
    }

    @Override
    public String resolveCanonicalHostname(String host) {
        return host;
    }

    private long remainingNanos() {
        Long bound = deadline.get();
        return bound == null ? defaultTimeoutNanos
                : Math.min(defaultTimeoutNanos, bound - System.nanoTime());
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            pool.shutdownNow();
        }
    }
}
