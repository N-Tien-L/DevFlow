package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Transport behaviour against a loopback TLS stub.
 *
 * <p>The production class pins DNS on the connection manager; the suite substitutes a connection
 * resolver so the stub's loopback address can be reached, while every other production setting (timeouts,
 * redirect handling, retry policy, TLS, shape/allow-list revalidation) stays exactly as shipped. Two
 * test-only seams exist for this: the connection {@link DnsResolver}, a scheme-port resolver that maps
 * HTTPS to the stub's ephemeral port, and a throwaway TLS context. No project test resources are used
 * because the module filters them.
 */
class ChatWebhookHttpClientTest {
    /** Synthetic stand-in for a provider path token. No real credential appears in this suite. */
    private static final String PATH_TOKEN = "fixture-webhook-path-token-8KQ2ZP";
    private static final String PAYLOAD = "{\"text\":\"fixture message\"}";
    private static final List<Integer> REDIRECTS = List.of(301, 302, 303, 307, 308);

    @TempDir
    static Path keyStoreDirectory;
    private static KeyStore keyStore;
    private static SSLContext clientTls;

    private HttpsServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicInteger resolutions = new AtomicInteger();
    private volatile int status = 200;
    private volatile String location;
    private ChatWebhookHttpClient client;

    @BeforeAll
    static void generateStubCertificate() throws Exception {
        Path keystore = keyStoreDirectory.resolve("stub.p12");
        Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        var process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "stub",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "1",
                "-dname", "CN=webhook.test", "-ext", "SAN=dns:webhook.test",
                "-storetype", "PKCS12", "-keystore", keystore.toString(),
                "-storepass", "changeit", "-keypass", "changeit")
                .redirectErrorStream(true)
                .start();
        process.getInputStream().readAllBytes();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).isZero();

        keyStore = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(keystore)) {
            keyStore.load(input, "changeit".toCharArray());
        }
        var keyManager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManager.init(keyStore, "changeit".toCharArray());
        var serverTls = SSLContext.getInstance("TLS");
        serverTls.init(keyManager.getKeyManagers(), null, null);
        clientTls = SSLContext.getInstance("TLS");
        clientTls.init(null, trustManagers(), null);
        STUB_TLS = serverTls;
    }

    private static javax.net.ssl.TrustManager[] trustManagers() throws Exception {
        var trustManager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManager.init(keyStore);
        return trustManager.getTrustManagers();
    }

    private static SSLContext STUB_TLS;

    @BeforeEach
    void start() throws Exception {
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(STUB_TLS));
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            if (location != null) {
                exchange.getResponseHeaders().add("Location", location);
            }
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
    }

    @AfterEach
    void stop() {
        if (client != null) {
            client.close();
        }
        server.stop(0);
    }

    /** Stands in for a validating resolver's already-validated answer: loopback, counted per attempt. */
    private DnsResolver stubConnectionResolver() {
        return new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                resolutions.incrementAndGet();
                return new InetAddress[] {InetAddress.getByName("127.0.0.1")};
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        };
    }

    private org.apache.hc.client5.http.SchemePortResolver stubPortResolver() {
        return host -> server.getAddress().getPort();
    }

    private void startClient(Map<String, List<String>> allowedHosts) {
        var properties = new NotificationWebhookProperties();
        Map<String, List<String>> configured = allowedHosts.isEmpty()
                ? Map.of("slack", List.of("webhook.test")) : allowedHosts;
        properties.setAllowedHosts(new LinkedHashMap<>(configured));
        properties.setHostAllowListEnabled(!allowedHosts.isEmpty());
        var validator = new ChatWebhookUrlValidator(properties, host -> {
            throw new AssertionError("admission DNS is covered by ChatWebhookUrlValidatorTest");
        });
        client = new ChatWebhookHttpClient(validator, stubConnectionResolver(), stubPortResolver(), clientTls);
    }

    private void startClient() {
        startClient(Map.of());
    }

    private URI target() {
        return URI.create("https://webhook.test/services/" + PATH_TOKEN);
    }

    private ChatWebhookHttpClient.Outcome post() {
        return client.post(ChatWebhookPlatform.SLACK, target(), PAYLOAD,
                System.nanoTime() + Duration.ofSeconds(10).toNanos());
    }

    @Test
    void postsThePayloadOnceAndReportsSuccess() {
        startClient();

        var outcome = post();

        assertThat(outcome.status()).isEqualTo(200);
        assertThat(outcome.outcome()).isEqualTo("sent");
        assertThat(outcome.redirectBlocked()).isFalse();
        assertThat(outcome.permanent()).isFalse();
        assertThat(requests).hasValue(1);
        assertThat(resolutions).hasValue(1);
        assertThat(outcome.toString()).doesNotContain(PATH_TOKEN).doesNotContain("webhook.test");
    }

    @Test
    void aRedirectIsRecordedAsBlockedAndNeverFollowedOrRetried() {
        status = 302;
        location = "https://elsewhere.invalid/next";
        startClient();

        var outcome = post();

        assertThat(outcome.redirectBlocked()).isTrue();
        assertThat(outcome.outcome()).isEqualTo("WEBHOOK_REDIRECT_BLOCKED");
        assertThat(outcome.permanent()).isTrue();
        assertThat(requests).hasValue(1);
        assertThat(resolutions).hasValue(1);
    }

    @Test
    void every3xxStatusIsBlocked() {
        location = "https://elsewhere.invalid/next";
        for (int code : REDIRECTS) {
            status = code;
            requests.set(0);
            resolutions.set(0);
            if (client != null) {
                client.close();
            }
            startClient();
            var outcome = post();
            assertThat(outcome.outcome()).as("status %s", code).isEqualTo("WEBHOOK_REDIRECT_BLOCKED");
            assertThat(requests).as("status %s", code).hasValue(1);
            assertThat(resolutions).as("status %s", code).hasValue(1);
            assertThat(outcome.permanent()).as("status %s", code).isTrue();
        }
    }

    @Test
    void aValidatedAnswerIsReusedByTheConnectionPoolAndNeverReResolvedMidAttempt() {
        // A second lookup would be hostile: the answer flips to a metadata address, which must be refused.
        var lookups = new AtomicInteger();
        var properties = new NotificationWebhookProperties();
        properties.setAllowedHosts(new LinkedHashMap<>(Map.of("slack", List.of("webhook.test"))));
        var validator = new ChatWebhookUrlValidator(properties, host -> {
            throw new AssertionError("admission DNS is covered by ChatWebhookUrlValidatorTest");
        });
        var flipping = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                lookups.incrementAndGet();
                return new InetAddress[] {InetAddress.getByName(
                        lookups.get() == 1 ? "127.0.0.1" : "169.254.169.254")};
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        };
        client = new ChatWebhookHttpClient(validator, flipping, stubPortResolver(), clientTls);

        assertThat(post().outcome()).isEqualTo("sent");
        assertThat(post().outcome()).isEqualTo("sent");

        // One validated answer for the pooled connection; the second attempt never re-resolves.
        assertThat(lookups).hasValue(1);
        assertThat(requests).hasValue(2);
    }

    @Test
    void aFreshPoolResolvesExactlyOncePerAttempt() {
        for (int attempt = 0; attempt < 2; attempt++) {
            resolutions.set(0);
            if (client != null) {
                client.close();
            }
            startClient();
            assertThat(post().outcome()).isEqualTo("sent");
            assertThat(resolutions).as("attempt %s", attempt).hasValue(1);
        }
        assertThat(requests).hasValue(2);
    }

    @Test
    void aNonHttpsTargetIsBlockedWithoutARequest() {
        startClient();

        var outcome = client.post(ChatWebhookPlatform.SLACK,
                URI.create("http://webhook.test/services/" + PATH_TOKEN), PAYLOAD,
                System.nanoTime() + Duration.ofSeconds(10).toNanos());

        assertThat(outcome.outcome()).isEqualTo("WEBHOOK_TARGET_BLOCKED");
        assertThat(requests).hasValue(0);
    }

    @Test
    void anExpiredDeadlineIsANetworkFailureWithoutARequest() {
        startClient();

        var outcome = client.post(ChatWebhookPlatform.SLACK, target(), PAYLOAD,
                System.nanoTime() - Duration.ofSeconds(1).toNanos());

        assertThat(outcome.outcome()).isEqualTo("WEBHOOK_NETWORK");
        assertThat(requests).hasValue(0);
    }

    @Test
    void theAllowListIsEnforcedAtConnectTimeWithoutDisclosingIt() {
        startClient(Map.of("teams", List.of("*.webhook.office.com")));

        var outcome = post();

        assertThat(outcome.outcome()).isEqualTo("WEBHOOK_TARGET_BLOCKED");
        assertThat(outcome.toString()).doesNotContain("webhook.office.com").doesNotContain(PATH_TOKEN);
        assertThat(requests).hasValue(0);
    }

    @Test
    void rejectsAnUnknownPlatformAndAMissingTarget() {
        startClient();

        assertThat(client.post(null, target(), PAYLOAD, System.nanoTime() + Duration.ofSeconds(5).toNanos())
                .outcome()).isEqualTo("WEBHOOK_TARGET_BLOCKED");
        assertThat(client.post(ChatWebhookPlatform.SLACK, null, PAYLOAD,
                System.nanoTime() + Duration.ofSeconds(5).toNanos()).outcome()).isEqualTo("WEBHOOK_TARGET_BLOCKED");
        assertThat(requests).hasValue(0);
    }

    @Test
    void classifiesClientAndServerErrorsDistinctly() {
        startClient();

        status = 410;
        var permanent = post();
        assertThat(permanent.outcome()).isEqualTo("WEBHOOK_REJECTED");
        assertThat(permanent.permanent()).isTrue();

        status = 503;
        var retryable = post();
        assertThat(retryable.outcome()).isEqualTo("WEBHOOK_UPSTREAM");
        assertThat(retryable.permanent()).isFalse();
    }

    /**
     * T-063 Task 4.2: chat providers signal rate limiting with 429 and request timeouts with 408.
     * Both are transient and must be retried as {@code WEBHOOK_UPSTREAM}, while every other 4xx stays a
     * permanent {@code WEBHOOK_REJECTED} that neither retries nor trips the breaker.
     */
    @Test
    void rateLimitsAndRequestTimeoutsAreRetriedWhileOtherClientErrorsStayPermanent() {
        startClient();

        for (int retryableCode : List.of(408, 429)) {
            status = retryableCode;
            var outcome = post();
            assertThat(outcome.outcome()).as("status %s", retryableCode)
                    .isEqualTo("WEBHOOK_UPSTREAM");
            assertThat(outcome.permanent()).isFalse();
        }
        for (int permanentCode : List.of(400, 401, 403, 404, 410, 422)) {
            status = permanentCode;
            var outcome = post();
            assertThat(outcome.outcome()).as("status %s", permanentCode)
                    .isEqualTo("WEBHOOK_REJECTED");
            assertThat(outcome.permanent()).isTrue();
        }
    }

    @Test
    void exposesThePinnedHardenedTransportConfiguration() {
        startClient();

        assertThat(client.connectTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(client.responseTimeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(client.redirectsDisabled()).isTrue();
        assertThat(client.automaticRetriesDisabled()).isTrue();
        assertThat(client.cookieManagementDisabled()).isTrue();
        assertThat(ChatWebhookHttpClient.redirectStatuses()).containsExactlyElementsOf(REDIRECTS);

        // The production constructor pins the validating resolver on the connection manager.
        var properties = new NotificationWebhookProperties();
        var validator = new ChatWebhookUrlValidator(properties, host -> {
            throw new UnknownHostException();
        });
        try (var production = new ChatWebhookHttpClient(validator,
                new ChatWebhookDnsResolver(2, Duration.ofSeconds(2)))) {
            assertThat(production.usesValidatingDnsResolver()).isTrue();
        }
    }

    @Test
    void aFailedAttemptNeverEchoesTheTarget() {
        startClient();
        server.stop(0);

        var outcome = post();

        assertThat(outcome.outcome()).isEqualTo("WEBHOOK_NETWORK");
        assertThat(outcome.failure()).isNotNull();
        assertThat(outcome.failure().getMessage()).doesNotContain(PATH_TOKEN).doesNotContain("webhook.test");
        assertThat(outcome.failure().getCause()).isNull();
    }

    @AfterAll
    static void clearStubState() {
        STUB_TLS = null;
        keyStore = null;
        clientTls = null;
    }

    @Test
    void theAnswerIsReadUpToALimitAndItsStatusDecides() {
        var written = new AtomicInteger();
        answer(200, output -> {
            byte[] block = new byte[8192];
            while (written.addAndGet(block.length) < 64 * 1024 * 1024) output.write(block);
        });
        startClient();

        assertThat(post().outcome()).as("the receiver had accepted the message").isEqualTo("sent");
        assertThat(written.get()).as("bytes the receiver got rid of").isLessThan(16 * 1024 * 1024);
    }

    @Test
    void oneDeadlineCoversAnAnswerThatNeverEnds() {
        // Establish TLS before the short deadline so it tests the streaming body after HTTP 500.
        startClient();
        assertThat(post().status()).isEqualTo(200);

        answer(500, output -> {
            for (int i = 0; i < 200; i++) {
                output.write('.');
                output.flush();
                pause(50);
            }
        });

        assertThat(timed(Duration.ofMillis(800), "WEBHOOK_UPSTREAM")).isLessThan(Duration.ofSeconds(3));
    }

    @Test
    void oneDeadlineCoversAReceiverThatNeverAnswers() {
        server.removeContext("/");
        server.createContext("/", exchange -> pause(6000));
        startClient();

        assertThat(timed(Duration.ofMillis(800), "WEBHOOK_NETWORK")).isLessThan(Duration.ofSeconds(3));
    }

    /** The name points to a public address when it is checked and to this machine when the connection opens. */
    @Test
    void anAddressThatChangesBetweenTheCheckAndTheConnectionIsRefused() throws Exception {
        for (String second : List.of("127.0.0.1", "169.254.169.254", "10.0.0.5", "::ffff:10.0.0.5", "fd00::1", "224.0.0.1")) {
            var lookups = new AtomicInteger();
            var dns = new ChatWebhookDnsResolver(2, Duration.ofSeconds(2), host -> new InetAddress[] {
                InetAddress.getByName(lookups.incrementAndGet() == 1 ? "93.184.216.34" : second)});
            var properties = new NotificationWebhookProperties();
            properties.setAllowedHosts(new LinkedHashMap<>(Map.of("slack", List.of("webhook.test"))));
            var validator = new ChatWebhookUrlValidator(properties, dns::resolve);
            assertThat(validator.validate(ChatWebhookPlatform.SLACK, target().toString()).host()).isEqualTo("webhook.test");
            try (dns; var changed = new ChatWebhookHttpClient(validator, dns, stubPortResolver(), clientTls)) {
                var outcome = changed.post(ChatWebhookPlatform.SLACK, target(), PAYLOAD,
                        System.nanoTime() + Duration.ofSeconds(3).toNanos());
                assertThat(outcome.outcome()).as(second).isEqualTo("WEBHOOK_DNS");
            }
            assertThat(lookups).as(second).hasValue(2);
        }
        assertThat(requests).hasValue(0);
    }

    private interface Answer {
        void write(OutputStream output) throws java.io.IOException;
    }

    private void answer(int code, Answer body) {
        server.removeContext("/");
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(code, 0);
            try (OutputStream output = exchange.getResponseBody()) {
                body.write(output);
            }
        });
    }

    private Duration timed(Duration limit, String expected) {
        long started = System.nanoTime();
        var outcome = client.post(ChatWebhookPlatform.SLACK, target(), PAYLOAD, started + limit.toNanos());
        assertThat(outcome.outcome()).isEqualTo(expected);
        return Duration.ofNanos(System.nanoTime() - started);
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }
}
