package io.devflow.gitci.internal;

import static io.devflow.gitci.internal.GitHubAppTransport.Failure.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.gitci.internal.GitHubAppTransport.ProviderFailure;
import io.devflow.gitci.internal.GitHubAppTransport.Reply;
import io.devflow.gitci.internal.GitHubPullRequestAppProperties.Binding;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

final class GitHubAppInstallationTokens {
    private static final Base64.Encoder JWT_ENCODING = Base64.getUrlEncoder().withoutPadding();
    private static final String JWT_HEADER = "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9";
    private final String appId;
    private final PrivateKey key;
    private final Clock clock;
    private final ObjectMapper json;
    private final Map<Binding, CompletableFuture<Token>> entries = new ConcurrentHashMap<>();

    GitHubAppInstallationTokens(String appId, PrivateKey key, Clock clock, ObjectMapper json) {
        this.appId = appId;
        this.key = key;
        this.clock = clock;
        this.json = json;
    }

    static GitHubAppInstallationTokens configured(GitHubPullRequestAppProperties settings, ObjectMapper json) {
        if (!settings.isEnabled()) {
            return new GitHubAppInstallationTokens(null, null, Clock.systemUTC(), json);
        }
        try (var file = Files.newInputStream(Path.of(settings.getPrivateKeyFile()))) {
            byte[] bytes = file.readNBytes(16_385);
            if (bytes.length > 16_384) {
                throw new IllegalArgumentException();
            }
            String pem = new String(bytes, StandardCharsets.US_ASCII).strip();
            if (!pem.startsWith("-----BEGIN PRIVATE KEY-----") || !pem.endsWith("-----END PRIVATE KEY-----")) {
                throw new IllegalArgumentException();
            }
            byte[] encoded = Base64.getDecoder().decode(pem
                    .replace("-----BEGIN PRIVATE KEY-----", "").replace("-----END PRIVATE KEY-----", "")
                    .replaceAll("\\s+", ""));
            var privateKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(encoded));
            return new GitHubAppInstallationTokens(settings.getAppId(), privateKey, Clock.systemUTC(), json);
        } catch (Exception ex) {
            throw new IllegalStateException("Cannot load GitHub PR App PKCS#8 signing key");
        }
    }

    String token(Binding binding, Mint mint, LongSupplier remainingNanos) {
        while (remainingNanos.getAsLong() > 0) {
            var current = entries.get(binding);
            if (current != null) {
                Token token = await(current, remainingNanos.getAsLong());
                if (token.refreshAt().isAfter(clock.instant())) {
                    return token.value();
                }
                entries.remove(binding, current);
                continue;
            }
            var proposed = new CompletableFuture<Token>();
            if (entries.putIfAbsent(binding, proposed) != null) {
                continue;
            }
            try {
                Token token = mint(binding, mint);
                proposed.complete(token);
                return token.value();
            } catch (RuntimeException ex) {
                proposed.completeExceptionally(ex);
                entries.remove(binding, proposed);
                throw ex;
            }
        }
        throw new ProviderFailure(BUDGET);
    }

    /** Replaces a missing token, or one that is due soon, while readers keep using the current one. */
    void refreshAhead(Binding binding, Mint mint, Duration ahead) {
        var current = entries.get(binding);
        if (current != null && (!current.isDone() || !current.isCompletedExceptionally()
                && current.resultNow().refreshAt().isAfter(clock.instant().plus(ahead)))) {
            return;
        }
        entries.put(binding, CompletableFuture.completedFuture(mint(binding, mint)));
    }

    void invalidate(Binding binding, String rejectedToken) {
        var current = entries.get(binding);
        if (current == null || !current.isDone() || current.isCompletedExceptionally()) {
            return;
        }
        // A late 401 must never evict a concurrent replacement.
        if (current.resultNow().value().equals(rejectedToken)) {
            entries.remove(binding, current);
        }
    }

    private Token mint(Binding binding, Mint exchange) {
        String body = "{\"repository_ids\":[" + binding.repositoryId()
                + "],\"permissions\":{\"checks\":\"read\",\"pull_requests\":\"read\"}}";
        var reply = exchange.call("/app/installations/" + binding.installationId() + "/access_tokens", jwt(), body);
        try {
            var token = reply.payload().path("token");
            var expiry = reply.payload().path("expires_at");
            if (!token.isTextual() || !token.textValue().matches("[A-Za-z0-9._-]{1,2048}") || !expiry.isTextual()) {
                throw new ProviderFailure(INVALID);
            }
            Instant refreshAt = Instant.parse(expiry.textValue()).minusSeconds(60);
            if (!refreshAt.isAfter(clock.instant())) {
                throw new ProviderFailure(INVALID);
            }
            return new Token(token.textValue(), refreshAt);
        } catch (java.time.DateTimeException ex) {
            throw new ProviderFailure(INVALID);
        }
    }

    private String jwt() {
        try {
            long now = clock.instant().getEpochSecond();
            byte[] claims = json.writeValueAsBytes(Map.of("iat", now - 60, "exp", now + 480, "iss", appId));
            String input = JWT_HEADER + "." + JWT_ENCODING.encodeToString(claims);
            Signature signer = Signature.getInstance("SHA256withRSA");
            signer.initSign(key);
            signer.update(input.getBytes(StandardCharsets.US_ASCII));
            return input + "." + JWT_ENCODING.encodeToString(signer.sign());
        } catch (Exception ex) {
            throw new ProviderFailure(REJECTED);
        }
    }

    private static Token await(CompletableFuture<Token> pending, long nanos) {
        if (nanos <= 0) {
            throw new ProviderFailure(BUDGET);
        }
        try {
            return pending.get(nanos, TimeUnit.NANOSECONDS);
        } catch (TimeoutException ex) {
            throw new ProviderFailure(BUDGET);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ProviderFailure(INTERRUPTED);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof ProviderFailure failure) {
                throw failure;
            }
            throw new ProviderFailure(REJECTED);
        }
    }

    @FunctionalInterface
    interface Mint {
        Reply call(String path, String jwt, String body);
    }

    private record Token(String value, Instant refreshAt) {}
}
