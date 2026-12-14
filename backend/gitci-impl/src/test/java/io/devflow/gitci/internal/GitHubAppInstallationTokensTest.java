package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.gitci.internal.GitHubAppTransport.Reply;
import io.devflow.gitci.internal.GitHubPullRequestAppProperties.Binding;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class GitHubAppInstallationTokensTest {
    @Test
    void sharesAnInflightRepositoryMintAndRefreshesAtExpiryMinusOneMinute() throws Exception {
        var json = new ObjectMapper();
        var now = new AtomicReference<>(Instant.parse("2026-12-12T10:00:00Z"));
        Clock clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { throw new UnsupportedOperationException(); }
            @Override public Instant instant() { return now.get(); }
        };
        var key = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        var tokens = new GitHubAppInstallationTokens("15", key.getPrivate(), clock, json);
        var binding = new Binding(11, 22);
        var mintStarted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var count = new AtomicInteger();
        GitHubAppInstallationTokens.Mint mint = (path, jwt, body) -> {
            int attempt = count.incrementAndGet();
            mintStarted.countDown();
            try {
                assertThat(release.await(3, TimeUnit.SECONDS)).isTrue();
                var sections = jwt.split("\\.");
                var decoder = java.util.Base64.getUrlDecoder();
                var verifier = java.security.Signature.getInstance("SHA256withRSA");
                verifier.initVerify(key.getPublic());
                verifier.update((sections[0] + "." + sections[1]).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                assertThat(verifier.verify(decoder.decode(sections[2]))).isTrue();
                assertThat(json.readTree(decoder.decode(sections[1])).path("iss").textValue()).isEqualTo("15");
                assertThat(path).isEqualTo("/app/installations/22/access_tokens");
                assertThat(json.readTree(body).path("repository_ids").toString()).isEqualTo("[11]");
                return new Reply(json.createObjectNode().put("token", "fixture-" + attempt)
                        .put("expires_at", now.get().plusSeconds(3600).toString()), false);
            } catch (Exception ex) {
                throw new AssertionError(ex);
            }
        };
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> tokens.token(binding, mint, () -> TimeUnit.SECONDS.toNanos(3)));
            assertThat(mintStarted.await(3, TimeUnit.SECONDS)).isTrue();
            var second = workers.submit(() -> tokens.token(binding, mint, () -> TimeUnit.SECONDS.toNanos(3)));
            release.countDown();
            assertThat(first.get(3, TimeUnit.SECONDS)).isEqualTo("fixture-1");
            assertThat(second.get(3, TimeUnit.SECONDS)).isEqualTo("fixture-1");

            now.updateAndGet(value -> value.plusSeconds(3539));
            assertThat(tokens.token(binding, mint, () -> TimeUnit.SECONDS.toNanos(3))).isEqualTo("fixture-1");
            now.updateAndGet(value -> value.plusSeconds(1));
            assertThat(tokens.token(binding, mint, () -> TimeUnit.SECONDS.toNanos(3))).isEqualTo("fixture-2");
            assertThat(count).hasValue(2);
        } finally {
            release.countDown();
            workers.shutdownNow();
        }
    }
}
