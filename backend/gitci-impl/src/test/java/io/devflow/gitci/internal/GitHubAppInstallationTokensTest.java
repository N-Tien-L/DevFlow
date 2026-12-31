package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.gitci.internal.GitHubAppInstallationTokens.CacheKey;
import io.devflow.gitci.internal.GitHubAppInstallationTokens.RepositoryAccess;
import io.devflow.gitci.internal.GitHubAppInstallationTokens.Scope;
import io.devflow.gitci.internal.GitHubAppTransport.ProviderFailure;
import io.devflow.gitci.internal.GitHubAppTransport.Reply;
import io.devflow.gitci.internal.GitHubPullRequestAppProperties.Binding;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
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
        var workspace = UUID.randomUUID();
        var repo = UUID.randomUUID();
        var binding = new CacheKey(workspace, repo, 1, new Binding(11, 22), Scope.PULL_REQUESTS);
        Runnable current = () -> {};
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
                return reply(json, body, attempt, now.get());
            } catch (Exception ex) {
                throw new AssertionError(ex);
            }
        };
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> tokens.token(binding, mint, () -> TimeUnit.SECONDS.toNanos(3), current));
            assertThat(mintStarted.await(3, TimeUnit.SECONDS)).isTrue();
            var second = workers.submit(() -> tokens.token(binding, mint, () -> TimeUnit.SECONDS.toNanos(3), current));
            release.countDown();
            assertThat(first.get(3, TimeUnit.SECONDS)).isEqualTo("fixture-1");
            assertThat(second.get(3, TimeUnit.SECONDS)).isEqualTo("fixture-1");

            now.updateAndGet(value -> value.plusSeconds(3539));
            assertThat(tokens.token(binding, mint, () -> TimeUnit.SECONDS.toNanos(3), current)).isEqualTo("fixture-1");
            now.updateAndGet(value -> value.plusSeconds(1));
            assertThat(tokens.token(binding, mint, () -> TimeUnit.SECONDS.toNanos(3), current)).isEqualTo("fixture-2");
            assertThat(count).hasValue(2);
            tokens.evict(workspace, UUID.randomUUID());
            assertThat(tokens.token(binding, mint, () -> TimeUnit.SECONDS.toNanos(3), current)).isEqualTo("fixture-2");
            tokens.evict(workspace, repo);
            assertThat(tokens.token(binding, mint, () -> TimeUnit.SECONDS.toNanos(3), current)).isEqualTo("fixture-3");
        } finally {
            release.countDown();
            workers.shutdownNow();
        }
    }

    @Test
    void isolatesScopeRepositoryAndGenerationAndDoesNotUseMintEvictedInFlight() throws Exception {
        var json = new ObjectMapper();
        var clock = Clock.fixed(Instant.parse("2026-12-12T10:00:00Z"), ZoneOffset.UTC);
        var key = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        var tokens = new GitHubAppInstallationTokens("15", key.getPrivate(), clock, json);
        var workspace = UUID.randomUUID();
        var repo = UUID.randomUUID();
        var binding = new Binding(11, 22);
        var count = new AtomicInteger();
        GitHubAppInstallationTokens.Mint mint = (path, jwt, body) ->
                reply(json, body, count.incrementAndGet(), clock.instant());
        var distinct = java.util.List.of(
                new CacheKey(workspace, repo, 1, binding, Scope.PULL_REQUESTS),
                new CacheKey(workspace, repo, 1, binding, Scope.ACTIONS),
                new CacheKey(workspace, repo, 2, binding, Scope.ACTIONS),
                new CacheKey(UUID.randomUUID(), repo, 1, binding, Scope.ACTIONS),
                new CacheKey(workspace, UUID.randomUUID(), 1, binding, Scope.ACTIONS),
                new CacheKey(workspace, repo, 1, new Binding(12, 22), Scope.ACTIONS));
        Runnable current = () -> {};
        for (var cacheKey : distinct) {
            tokens.token(cacheKey, mint, () -> TimeUnit.SECONDS.toNanos(3), current);
        }
        assertThat(count).hasValue(distinct.size());

        tokens.evict(workspace, repo);
        assertThatThrownBy(() -> tokens.token(distinct.getFirst(), (path, jwt, body) -> {
            tokens.evict(workspace, repo);
            return mint.call(path, jwt, body);
        }, () -> TimeUnit.SECONDS.toNanos(3), current))
                .isInstanceOfSatisfying(ProviderFailure.class,
                        failure -> assertThat(failure.category()).isEqualTo(GitHubAppTransport.Failure.BINDING_CHANGED));
        assertThat(tokens.token(distinct.getFirst(), mint, () -> TimeUnit.SECONDS.toNanos(3), current))
                .isEqualTo("fixture-8");
        assertThat(tokens.token(distinct.get(3), mint, () -> TimeUnit.SECONDS.toNanos(3), current))
                .isEqualTo("fixture-4");
    }

    @Test
    void onlyCompleteExactMintResponsesProvePresenceOrAbsence() throws Exception {
        var json = new ObjectMapper();
        var now = Instant.parse("2026-12-12T10:00:00Z");
        var clock = Clock.fixed(now, ZoneOffset.UTC);
        var key = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        var tokens = new GitHubAppInstallationTokens("15", key.getPrivate(), clock, json);
        var count = new AtomicInteger();
        GitHubAppInstallationTokens.Mint valid = (path, jwt, body) ->
                reply(json, body, count.incrementAndGet(), now);
        assertThat(tokens.verifyRepositoryAccess(22, 11, valid)).isEqualTo(RepositoryAccess.PRESENT);
        assertThat(tokens.verifyRepositoryAccess(22, 11, (path, jwt, body) -> {
            var result = reply(json, body, count.incrementAndGet(), now).payload();
            ((com.fasterxml.jackson.databind.node.ObjectNode) result).putArray("repositories");
            return new Reply(result, false);
        })).isEqualTo(RepositoryAccess.ABSENT);
        assertThat(tokens.verifyRepositoryAccess(22, 11, (path, jwt, body) -> {
            var result = reply(json, body, count.incrementAndGet(), now).payload();
            ((com.fasterxml.jackson.databind.node.ObjectNode) result).putArray("repositories")
                    .addObject().put("id", 12);
            return new Reply(result, false);
        })).isEqualTo(RepositoryAccess.UNKNOWN);
        assertThat(tokens.verifyRepositoryAccess(22, 11, (path, jwt, body) -> {
            var result = (com.fasterxml.jackson.databind.node.ObjectNode) reply(json, body,
                    count.incrementAndGet(), now).payload();
            result.remove("token");
            return new Reply(result, false);
        })).isEqualTo(RepositoryAccess.UNKNOWN);
        assertThat(tokens.verifyRepositoryAccess(22, 11, (path, jwt, body) -> {
            var result = (com.fasterxml.jackson.databind.node.ObjectNode) reply(json, body,
                    count.incrementAndGet(), now).payload();
            result.put("expires_at", "not-a-date");
            return new Reply(result, false);
        })).isEqualTo(RepositoryAccess.UNKNOWN);
    }

    private static Reply reply(ObjectMapper json, String body, int attempt, Instant now) {
        try {
            var request = json.readTree(body);
            var result = json.createObjectNode().put("token", "fixture-" + attempt)
                    .put("expires_at", now.plusSeconds(3600).toString());
            result.set("permissions", request.path("permissions"));
            result.putArray("repositories").addObject().put("id", request.path("repository_ids").get(0).longValue());
            return new Reply(result, false);
        } catch (java.io.IOException ex) {
            throw new AssertionError(ex);
        }
    }
}
