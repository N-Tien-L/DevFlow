package io.devflow.notification.internal;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLContext;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;

/**
 * Outbound transport for workspace chat webhooks (design D6).
 *
 * <p>Mirrors {@code gitci-impl/.../GitHubActionsReadClient.java:100-113, 309-363} without importing it:
 * one pooled connection manager whose {@link DnsResolver} is the validating, deadline-bounded
 * {@link ChatWebhookDnsResolver}. The manager connects to the exact addresses that were validated, so it
 * never performs a second lookup (a DNS answer that changes after validation cannot redirect the
 * connection). Redirects, automatic retries, cookie management and auth caching are disabled, and the
 * timeouts are fixed at connect 5 s / response 10 s. Any 3xx answer is reported as
 * {@code WEBHOOK_REDIRECT_BLOCKED} and is neither followed nor retried.
 *
 * <p>Outcomes and failures never carry the URL, its host or its path (C9). The resolver runs on a
 * bounded pool of platform threads and is shut down by {@link #close()}.
 */
class ChatWebhookHttpClient implements AutoCloseable {
    static final String REDIRECT_BLOCKED = "WEBHOOK_REDIRECT_BLOCKED";
    static final String TARGET_BLOCKED = "WEBHOOK_TARGET_BLOCKED";
    static final String DNS_FAILED = "WEBHOOK_DNS";
    static final String NETWORK_FAILED = "WEBHOOK_NETWORK";
    static final String SENT = "sent";
    static final String REJECTED = "WEBHOOK_REJECTED";
    static final String UPSTREAM_FAILED = "WEBHOOK_UPSTREAM";
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(10);
    private static final int MAX_CONNECTIONS = 8;
    /** More of an answer is never read. Nobody looks at the text. */
    private static final int MAX_ANSWER_BYTES = 16 * 1024;
    private static final List<Integer> REDIRECTS = List.of(301, 302, 303, 307, 308);

    /** One attempt's result. {@link #toString()} never includes the target URL. */
    record Outcome(int status, String outcome, boolean redirectBlocked, Throwable failure) {
        static Outcome blocked() {
            return new Outcome(0, TARGET_BLOCKED, false, null);
        }

        static Outcome failed(String outcome, Throwable failure) {
            return new Outcome(0, outcome, false, failure);
        }

        boolean permanent() {
            return TARGET_BLOCKED.equals(outcome) || REDIRECT_BLOCKED.equals(outcome)
                    || REJECTED.equals(outcome);
        }

        @Override
        public String toString() {
            return "Outcome[status=" + status + ", outcome=" + outcome + ", redirectBlocked="
                    + redirectBlocked + "]";
        }
    }

    private final ChatWebhookUrlValidator validator;
    private final ChatWebhookDnsResolver dns;
    private final CloseableHttpClient client;
    /** False when every message has to look its host up and check the address again. */
    private final boolean reusesConnections;
    /** Ends an attempt at its deadline. The timeouts of the client only cover one read each. */
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "notification-webhook-deadline");
        thread.setDaemon(true);
        return thread;
    });

    ChatWebhookHttpClient(ChatWebhookUrlValidator validator, ChatWebhookDnsResolver pinned) {
        this(validator, pinned, true);
    }

    ChatWebhookHttpClient(ChatWebhookUrlValidator validator, ChatWebhookDnsResolver pinned, boolean reusesConnections) {
        this(validator, pinned, null, pinned, null, reusesConnections);
    }

    /**
     * Test seam: a stub connection resolver, an optional scheme-port resolver and a throwaway TLS context.
     * Production pins {@link ChatWebhookDnsResolver} and the default 443 port resolver.
     */
    ChatWebhookHttpClient(ChatWebhookUrlValidator validator, DnsResolver connectionResolver,
            org.apache.hc.client5.http.SchemePortResolver portResolver, SSLContext sslContext) {
        this(validator, connectionResolver, portResolver, sslContext, true);
    }

    ChatWebhookHttpClient(ChatWebhookUrlValidator validator, DnsResolver connectionResolver,
            org.apache.hc.client5.http.SchemePortResolver portResolver, SSLContext sslContext, boolean reusesConnections) {
        this(validator, connectionResolver, portResolver, null, sslContext, reusesConnections);
    }

    private ChatWebhookHttpClient(ChatWebhookUrlValidator validator, DnsResolver connectionResolver,
            org.apache.hc.client5.http.SchemePortResolver portResolver, ChatWebhookDnsResolver dns,
            SSLContext sslContext, boolean reusesConnections) {
        this.validator = validator;
        this.dns = dns;
        this.reusesConnections = reusesConnections;
        this.client = build(connectionResolver, portResolver, sslContext, reusesConnections);
        this.deadlines.setRemoveOnCancelPolicy(true);
    }

    private static CloseableHttpClient build(DnsResolver connectionResolver,
            org.apache.hc.client5.http.SchemePortResolver portResolver, SSLContext sslContext,
            boolean reusesConnections) {
        Timeout response = Timeout.of(RESPONSE_TIMEOUT);
        var connectionsBuilder = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(connectionResolver)
                .setMaxConnTotal(MAX_CONNECTIONS)
                .setMaxConnPerRoute(MAX_CONNECTIONS)
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.of(CONNECT_TIMEOUT))
                        .setSocketTimeout(response)
                        .build());
        if (portResolver != null) {
            connectionsBuilder.setSchemePortResolver(portResolver);
        }
        if (sslContext != null) {
            // Test seam only: production leaves the default strategy (system trust store, hostname check).
            connectionsBuilder.setSSLSocketFactory(
                    org.apache.hc.client5.http.ssl.SSLConnectionSocketFactoryBuilder.create()
                            .setSslContext(sslContext)
                            .build());
        }
        var connections = connectionsBuilder.build();
        var clientBuilder = HttpClients.custom()
                .setConnectionManager(connections)
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setResponseTimeout(response)
                        .setConnectionRequestTimeout(Timeout.of(CONNECT_TIMEOUT))
                        .setHardCancellationEnabled(true)
                        .build())
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .disableCookieManagement()
                .disableAuthCaching()
                .disableContentCompression()
                .setUserAgent("DevFlow Webhooks");
        if (!reusesConnections) {
            clientBuilder.setConnectionReuseStrategy((message, answer, context) -> false);
        }
        if (portResolver != null) {
            clientBuilder.setRoutePlanner(portResolver instanceof org.apache.hc.client5.http.routing.HttpRoutePlanner planner
                    ? planner
                    : new org.apache.hc.client5.http.impl.routing.DefaultRoutePlanner(portResolver));
        }
        return clientBuilder.build();
    }

    /**
     * Posts {@code payload} to {@code url} once, within {@code deadlineNanos} ({@link System#nanoTime()}).
     * Connect-time shape and allow-list rules are re-applied first; the pinned resolver owns DNS and the
     * registry of validated addresses.
     */
    Outcome post(ChatWebhookPlatform platform, URI url, String payload, long deadlineNanos) {
        ChatWebhookUrlValidator.Target target;
        try {
            target = validator.validateShape(platform, url);
        } catch (ChatWebhookException ex) {
            return Outcome.blocked();
        }
        HttpPost request;
        try {
            request = new HttpPost(target.uri());
            request.setEntity(new StringEntity(payload == null ? "" : payload, ContentType.APPLICATION_JSON));
        } catch (RuntimeException ex) {
            // Never chain the cause: these messages can carry the raw URL.
            return Outcome.blocked();
        }
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0) {
            return Outcome.failed(NETWORK_FAILED, null);
        }
        if (dns != null) {
            dns.setDeadline(deadlineNanos);
        }
        var timer = deadlines.schedule(request::cancel, remaining, TimeUnit.NANOSECONDS);
        var status = new AtomicInteger();
        try {
            client.execute(request, response -> {
                status.set(response.getCode());
                if (!endsWithin(response.getEntity(), MAX_ANSWER_BYTES)) {
                    request.cancel();
                    // The client would read the rest of an entity that it still knows.
                    response.setEntity(null);
                }
                return null;
            });
            return classify(status.get());
        } catch (java.net.UnknownHostException ex) {
            return Outcome.failed(DNS_FAILED, sanitized(ex));
        } catch (IOException | RuntimeException ex) {
            // The receiver has decided once its status is here, even if the rest of the answer never came.
            return status.get() > 0 ? classify(status.get()) : Outcome.failed(NETWORK_FAILED, sanitized(ex));
        } finally {
            timer.cancel(false);
            if (dns != null) {
                dns.clearDeadline();
            }
        }
    }

    private static boolean endsWithin(HttpEntity entity, int limit) throws IOException {
        if (entity == null) {
            return true;
        }
        var content = entity.getContent();
        return content == null || content.readNBytes(limit + 1).length <= limit;
    }

    /**
     * T-063 Task 4.2: chat providers signal rate limiting with {@code 429} and request timeouts with
     * {@code 408}. Both are transient — a later attempt can succeed — so they are classified as
     * {@code WEBHOOK_UPSTREAM} like a 5xx, while every other 4xx stays a permanent
     * {@code WEBHOOK_REJECTED} that is never retried.
     */
    private static Outcome classify(int status) {
        if (status >= 300 && status < 400) {
            return new Outcome(status, REDIRECT_BLOCKED, true, null);
        }
        if (status >= 200 && status < 300) {
            return new Outcome(status, SENT, false, null);
        }
        if (status == 408 || status == 429) {
            return new Outcome(status, UPSTREAM_FAILED, false, null);
        }
        if (status >= 400 && status < 500) {
            return new Outcome(status, REJECTED, false, null);
        }
        return new Outcome(status, UPSTREAM_FAILED, false, null);
    }

    /** A failure marker that names only the exception type, never the request target. */
    private static Throwable sanitized(Exception cause) {
        return new IllegalStateException(cause.getClass().getSimpleName());
    }

    Duration connectTimeout() {
        return CONNECT_TIMEOUT;
    }

    Duration responseTimeout() {
        return RESPONSE_TIMEOUT;
    }

    boolean redirectsDisabled() {
        return true;
    }

    boolean automaticRetriesDisabled() {
        return true;
    }

    boolean cookieManagementDisabled() {
        return true;
    }

    static List<Integer> redirectStatuses() {
        return REDIRECTS;
    }

    boolean usesValidatingDnsResolver() {
        return dns != null;
    }

    @PreDestroy
    @Override
    public void close() {
        try {
            client.close();
        } catch (IOException ignored) {
            // Closing a pooled client never fails a delivery outcome.
        }
        deadlines.shutdownNow();
        if (dns != null) {
            dns.close();
        }
    }
}
