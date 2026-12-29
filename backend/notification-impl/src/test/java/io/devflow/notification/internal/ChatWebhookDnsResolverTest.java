package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ChatWebhookDnsResolverTest {
    private static InetAddress address(String literal) throws UnknownHostException {
        return InetAddress.getByName(literal);
    }

    @Test
    void returnsOnlyValidatedPublicAddresses() throws Exception {
        var resolver = new ChatWebhookDnsResolver(2, Duration.ofSeconds(2),
                host -> new InetAddress[] {address("93.184.216.34"), address("2606:4700:4700::1111")});
        try {
            assertThat(resolver.resolve("webhook.example.com")).hasSize(2);
        } finally {
            resolver.close();
        }
    }

    @Test
    void rejectsTheWholeAnswerWhenAnyAddressIsNotPublic() {
        for (String blocked : new String[] {"127.0.0.1", "10.0.0.5", "169.254.169.254", "192.168.1.1",
                "::1", "fd12:3456::1", "::ffff:10.0.0.5"}) {
            var resolver = new ChatWebhookDnsResolver(2, Duration.ofSeconds(2), host -> {
                try {
                    return new InetAddress[] {address("93.184.216.34"), address(blocked)};
                } catch (UnknownHostException ex) {
                    throw new IllegalStateException(ex);
                }
            });
            try {
                assertThatThrownBy(() -> resolver.resolve("webhook.example.com"))
                        .as(blocked)
                        .isInstanceOf(UnknownHostException.class)
                        .hasMessageNotContaining("webhook.example.com");
            } finally {
                resolver.close();
            }
        }
    }

    @Test
    void rejectsEmptyAnswersAndLookupFailures() {
        var empty = new ChatWebhookDnsResolver(2, Duration.ofSeconds(2), host -> new InetAddress[0]);
        try {
            assertThatThrownBy(() -> empty.resolve("webhook.example.com"))
                    .isInstanceOf(UnknownHostException.class);
        } finally {
            empty.close();
        }
        var failing = new ChatWebhookDnsResolver(2, Duration.ofSeconds(2), host -> {
            throw new UnknownHostException();
        });
        try {
            assertThatThrownBy(() -> failing.resolve("webhook.example.com"))
                    .isInstanceOf(UnknownHostException.class);
        } finally {
            failing.close();
        }
    }

    @Test
    void boundsResolveByTheAttemptDeadline() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        var resolver = new ChatWebhookDnsResolver(1, Duration.ofSeconds(30), host -> {
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return new InetAddress[] {address("93.184.216.34")};
        });
        try {
            resolver.setDeadline(System.nanoTime() + Duration.ofMillis(250).toNanos());
            long started = System.nanoTime();
            assertThatThrownBy(() -> resolver.resolve("webhook.example.com"))
                    .isInstanceOf(UnknownHostException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
        } finally {
            release.countDown();
            resolver.close();
        }
    }

    @Test
    void resolvesOnBoundedPlatformThreads() throws Exception {
        var thread = new AtomicReference<Thread>();
        var resolver = new ChatWebhookDnsResolver(2, Duration.ofSeconds(2), host -> {
            thread.set(Thread.currentThread());
            return new InetAddress[] {address("93.184.216.34")};
        });
        try {
            resolver.resolve("webhook.example.com");
            assertThat(thread.get().isVirtual()).isFalse();
            assertThat(thread.get().getName()).startsWith("notification-webhook-dns");
        } finally {
            resolver.close();
        }
    }

    @Test
    void failsClosedAfterShutdownInsteadOfHanging() {
        var resolver = new ChatWebhookDnsResolver(2, Duration.ofSeconds(2),
                host -> new InetAddress[] {address("93.184.216.34")});
        resolver.close();
        assertThatThrownBy(() -> resolver.resolve("webhook.example.com"))
                .isInstanceOf(UnknownHostException.class);
        assertThat(resolver.resolveCanonicalHostname("webhook.example.com")).isEqualTo("webhook.example.com");
    }

    @Test
    void rejectsABlankHostWithoutResolving() {
        var calls = new AtomicInteger();
        var resolver = new ChatWebhookDnsResolver(1, Duration.ofSeconds(2), host -> {
            calls.incrementAndGet();
            return new InetAddress[] {address("93.184.216.34")};
        });
        try {
            assertThatThrownBy(() -> resolver.resolve("  ")).isInstanceOf(UnknownHostException.class);
            assertThat(calls).hasValue(0);
        } finally {
            resolver.close();
        }
    }
}
