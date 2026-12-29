package io.devflow.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.auth.internal.security.RateLimiterService;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * T-046 verification: ensures nginx forwards client IP/protocol headers, Tomcat's RemoteIpValve
 * configured from main application.yml isolates per-IP rate-limit buckets behind trusted internal
 * proxies, and spoofed X-Forwarded-For headers from untrusted public peers cannot bypass rate limits.
 */
class ProxyClientIpForwardingIntegrationTest {

    private static final String LOGIN_BODY = "{\"email\":\"nonexistent@devflow.test\",\"password\":\"WrongPass!1\"}";

    @Nested
    @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
    class TrustedInternalProxyTest {

        @DynamicPropertySource
        static void registerProductionProxySettings(DynamicPropertyRegistry registry) throws IOException {
            PropertySource<?> mainYaml = loadMainApplicationYaml();
            registry.add("server.forward-headers-strategy", () -> resolveDefault(mainYaml, "server.forward-headers-strategy"));
            registry.add("server.tomcat.remoteip.remote-ip-header", () -> resolveDefault(mainYaml, "server.tomcat.remoteip.remote-ip-header"));
            registry.add("server.tomcat.remoteip.protocol-header", () -> resolveDefault(mainYaml, "server.tomcat.remoteip.protocol-header"));
            registry.add("server.tomcat.remoteip.internal-proxies", () -> resolveDefault(mainYaml, "server.tomcat.remoteip.internal-proxies"));
        }

        @LocalServerPort
        private int port;

        @Autowired
        private RateLimiterService rateLimiter;

        private final HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        @BeforeEach
        void resetBuckets() {
            rateLimiter.clearAll();
        }

        @Test
        void separatesRateLimitBucketsForDistinctClientIpsAndBlocksSpoofedHeaderPrefix() throws Exception {
            String clientA = "198.51.100.10";
            String clientB = "198.51.100.20";
            String spoofedClient = "198.51.100.99";

            // Login policy allows 5 requests per minute per client IP.
            for (int i = 0; i < 5; i++) {
                HttpResponse<String> resp = postLogin(port, http, clientA);
                assertThat(resp.statusCode())
                        .as("Client A attempt %d should not be rate limited", i + 1)
                        .isNotEqualTo(429);
            }

            // 6th request from Client A hits 429 RATE_LIMIT_EXCEEDED.
            HttpResponse<String> clientABlocked = postLogin(port, http, clientA);
            assertThat(clientABlocked.statusCode()).isEqualTo(429);
            assertThat(clientABlocked.body()).contains("RATE_LIMIT_EXCEEDED");

            // Client B behind the same nginx proxy gets its own separate bucket and is NOT rate limited.
            HttpResponse<String> clientBAllowed = postLogin(port, http, clientB);
            assertThat(clientBAllowed.statusCode()).isNotEqualTo(429);

            // Client A tries to spoof X-Forwarded-For: 198.51.100.99; nginx appends real peer 198.51.100.10.
            // Because 198.51.100.10 is NOT in internal-proxies, Tomcat stops at 198.51.100.10 -> still 429!
            HttpResponse<String> spoofAttempt = postLogin(port, http, spoofedClient + ", " + clientA);
            assertThat(spoofAttempt.statusCode()).isEqualTo(429);
        }

        @Test
        void verifiesNginxConfigAndMainApplicationYamlProxyTrustPolicy() throws Exception {
            Path repoRoot = resolveRepoRoot();
            String nginxConf = Files.readString(repoRoot.resolve("frontend/nginx.conf"), StandardCharsets.UTF_8);

            for (String locationPrefix : List.of(
                    "location = /api/v1/gitci/webhook/github",
                    "location = /api/v1/auth/oauth/github/callback",
                    "location /api/",
                    "location /ws",
                    "location /sse",
                    "location /mcp/")) {
                String block = extractNginxBlock(nginxConf, locationPrefix);
                assertThat(block)
                        .as("nginx location '%s' must forward X-Forwarded-For and X-Forwarded-Proto", locationPrefix)
                        .contains("proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;")
                        .contains("proxy_set_header X-Forwarded-Proto $scheme;");
            }

            PropertySource<?> mainYaml = loadMainApplicationYaml();
            Pattern pattern = Pattern.compile(resolveDefault(mainYaml, "server.tomcat.remoteip.internal-proxies"));

            // Trusted internal / Docker / PaaS proxy ranges must match
            for (String internalIp : List.of(
                    "127.0.0.1", "10.0.0.5", "172.16.0.1", "172.18.0.4", "172.31.255.254",
                    "192.168.1.10", "169.254.169.254", "100.64.0.2", "100.127.255.254", "::1")) {
                assertThat(pattern.matcher(internalIp).matches())
                        .as("Expected internal proxy IP %s to be trusted", internalIp)
                        .isTrue();
            }

            // Public internet IPs and out-of-range neighbors must NEVER match
            for (String publicIp : List.of(
                    "203.0.113.50", "198.51.100.7", "8.8.8.8", "1.1.1.1",
                    "172.15.255.254", "172.32.0.1", "100.63.255.254", "100.128.0.1")) {
                assertThat(pattern.matcher(publicIp).matches())
                        .as("Expected public IP %s to NOT be trusted as internal proxy", publicIp)
                        .isFalse();
            }
        }
    }

    @Nested
    @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
    class UntrustedPeerIgnoresSpoofedHeaderTest {

        @DynamicPropertySource
        static void registerStrictNonLoopbackInternalProxy(DynamicPropertyRegistry registry) {
            registry.add("server.forward-headers-strategy", () -> "native");
            registry.add("server.tomcat.remoteip.remote-ip-header", () -> "X-Forwarded-For");
            registry.add("server.tomcat.remoteip.protocol-header", () -> "X-Forwarded-Proto");
            // Deliberately exclude loopback (127.0.0.1) to simulate a direct untrusted public peer.
            registry.add("server.tomcat.remoteip.internal-proxies", () -> "10\\.0\\.0\\.1");
        }

        @LocalServerPort
        private int port;

        @Autowired
        private RateLimiterService rateLimiter;

        private final HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        @BeforeEach
        void resetBuckets() {
            rateLimiter.clearAll();
        }

        @Test
        void ignoresSpoofedForwardedHeaderWhenDirectPeerIsNotATrustedInternalProxy() throws Exception {
            // Even though each request sends a different X-Forwarded-For IP, direct peer 127.0.0.1
            // is NOT in internal-proxies -> Tomcat ignores X-Forwarded-For and rate-limits by 127.0.0.1.
            for (int i = 0; i < 5; i++) {
                HttpResponse<String> resp = postLogin(port, http, "203.0.113." + (10 + i));
                assertThat(resp.statusCode()).isNotEqualTo(429);
            }
            HttpResponse<String> sixthWithNewSpoofedIp = postLogin(port, http, "203.0.113.99");
            assertThat(sixthWithNewSpoofedIp.statusCode()).isEqualTo(429);
            assertThat(sixthWithNewSpoofedIp.body()).contains("RATE_LIMIT_EXCEEDED");
        }
    }

    private static HttpResponse<String> postLogin(int port, HttpClient http, String xff) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/auth/login"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", xff)
                .header("X-Forwarded-Proto", "https")
                .POST(HttpRequest.BodyPublishers.ofString(LOGIN_BODY))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static PropertySource<?> loadMainApplicationYaml() throws IOException {
        Path mainYaml = resolveRepoRoot().resolve("backend/app/src/main/resources/application.yml");
        return new YamlPropertySourceLoader()
                .load("mainApp", new FileSystemResource(mainYaml))
                .get(0);
    }

    private static String resolveDefault(PropertySource<?> source, String key) {
        String raw = String.valueOf(source.getProperty(key));
        int colon = raw.indexOf(':');
        if (raw.startsWith("${") && raw.endsWith("}") && colon > 2) {
            return raw.substring(colon + 1, raw.length() - 1);
        }
        return raw;
    }

    private static String extractNginxBlock(String nginxConf, String locationPrefix) {
        Pattern p = Pattern.compile(Pattern.quote(locationPrefix) + "\\s*\\{([^}]*)\\}", Pattern.DOTALL);
        Matcher m = p.matcher(nginxConf);
        assertThat(m.find()).as("Could not find nginx block for %s", locationPrefix).isTrue();
        return m.group(1);
    }

    private static Path resolveRepoRoot() {
        for (Path candidate : List.of(Path.of(".."), Path.of("../.."), Path.of("."))) {
            Path normalized = candidate.toAbsolutePath().normalize();
            if (Files.isRegularFile(normalized.resolve("frontend/nginx.conf"))
                    && Files.isRegularFile(normalized.resolve("backend/settings.gradle.kts"))) {
                return normalized;
            }
        }
        throw new IllegalStateException("Could not resolve repo root from " + Path.of("").toAbsolutePath());
    }
}
