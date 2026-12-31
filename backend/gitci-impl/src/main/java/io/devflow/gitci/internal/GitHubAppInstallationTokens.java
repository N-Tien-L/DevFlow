package io.devflow.gitci.internal;

import static io.devflow.gitci.internal.GitHubAppTransport.Failure.*;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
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
    private final Map<CacheKey, CompletableFuture<Token>> entries = new ConcurrentHashMap<>();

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

    String token(CacheKey key, Mint mint, LongSupplier remainingNanos, Runnable requireCurrent) {
        while (remainingNanos.getAsLong() > 0) {
            requireCurrent.run();
            var current = entries.get(key);
            if (current != null) {
                Token token = await(current, remainingNanos.getAsLong());
                if (token.refreshAt().isAfter(clock.instant())) {
                    requireCurrent.run();
                    if (entries.get(key) != current) throw new ProviderFailure(BINDING_CHANGED);
                    return token.value();
                }
                entries.remove(key, current);
                continue;
            }
            var proposed = new CompletableFuture<Token>();
            if (entries.putIfAbsent(key, proposed) != null) {
                continue;
            }
            try {
                requireCurrent.run();
                Token token = mint(key, mint);
                requireCurrent.run();
                if (entries.get(key) != proposed) throw new ProviderFailure(BINDING_CHANGED);
                proposed.complete(token);
                return token.value();
            } catch (RuntimeException ex) {
                proposed.completeExceptionally(ex);
                entries.remove(key, proposed);
                throw ex;
            }
        }
        throw new ProviderFailure(BUDGET);
    }

    void evict(UUID workspace, UUID repository) {
        entries.keySet().removeIf(key -> key.workspace().equals(workspace) && key.repository().equals(repository));
    }

    void evictWorkspace(UUID workspace) {
        entries.keySet().removeIf(key -> key.workspace().equals(workspace));
    }

    void evictRevision(UUID workspace, UUID repository, long revision) {
        entries.keySet().removeIf(key -> key.workspace().equals(workspace) && key.repository().equals(repository)
                && key.revision() == revision);
    }

    void clearExpired() {
        Instant now = clock.instant();
        entries.forEach((key, entry) -> {
            if (entry.isDone() && !entry.isCompletedExceptionally() && !entry.resultNow().refreshAt().isAfter(now)) {
                entries.remove(key, entry);
            }
        });
    }

    void invalidate(CacheKey key, String rejectedToken) {
        var current = entries.get(key);
        if (current == null || !current.isDone() || current.isCompletedExceptionally()) {
            return;
        }
        // A late 401 must never evict a concurrent replacement.
        if (current.resultNow().value().equals(rejectedToken)) {
            entries.remove(key, current);
        }
    }

    private Token mint(CacheKey key, Mint exchange) {
        Binding binding = key.binding();
        String body = "{\"repository_ids\":[" + binding.repositoryId()
                + "],\"permissions\":" + key.scope().permissions + "}";
        var reply = exchange.call("/app/installations/" + binding.installationId() + "/access_tokens", jwt(), body);
        try {
            if (key.scope() != Scope.LEGACY_PULL_REQUESTS) verifyScope(key, reply.payload());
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

    private static void verifyScope(CacheKey key, JsonNode payload) {
        var repositories = payload.path("repositories");
        var id = repositories.path(0).path("id");
        var permissions = payload.path("permissions");
        String required = key.scope() == Scope.ACTIONS ? "actions" : "pull_requests";
        if (!repositories.isArray() || repositories.size() != 1 || !id.isIntegralNumber()
                || !id.canConvertToLong() || id.longValue() != key.binding().repositoryId()
                || (payload.has("repository_selection") && !"selected".equals(payload.path("repository_selection").textValue()))
                || !"read".equals(permissions.path(required).textValue())
                || (permissions.has("metadata") && !"read".equals(permissions.path("metadata").textValue()))
                || permissions.size() != (permissions.has("metadata") ? 2 : 1)) {
            throw new ProviderFailure(INVALID);
        }
    }

    record CacheKey(UUID workspace, UUID repository, long revision, Binding binding, Scope scope) {}

    enum RepositoryAccess { PRESENT, ABSENT, UNKNOWN }

    enum Scope {
        LEGACY_PULL_REQUESTS("{\"checks\":\"read\",\"pull_requests\":\"read\"}"),
        PULL_REQUESTS("{\"pull_requests\":\"read\"}"),
        ACTIONS("{\"actions\":\"read\"}");

        private final String permissions;

        Scope(String permissions) {
            this.permissions = permissions;
        }
    }

    /** Verifies current access with an uncached, metadata-only exchange for the exact repository. */
    boolean verifyRepository(long installationId, long repositoryId, Mint exchange) {
        return verifyRepositoryAccess(installationId, repositoryId, exchange) == RepositoryAccess.PRESENT;
    }

    RepositoryAccess verifyRepositoryAccess(long installationId, long repositoryId, Mint exchange) {
        String scope = "{\"repository_ids\":[" + repositoryId + "],\"permissions\":{\"metadata\":\"read\"}}";
        var payload = exchange.call("/app/installations/" + installationId + "/access_tokens", jwt(), scope)
                .payload();
        var token = payload.path("token");
        var expiry = payload.path("expires_at");
        var permissions = payload.path("permissions");
        if (!token.isTextual() || !token.textValue().matches("[A-Za-z0-9._-]{1,2048}")
                || !expiry.isTextual() || !permissions.isObject()
                || !"read".equals(permissions.path("metadata").textValue())
                || (payload.has("repository_selection")
                    && !"selected".equals(payload.path("repository_selection").textValue()))) {
            return RepositoryAccess.UNKNOWN;
        }
        try {
            if (!Instant.parse(expiry.textValue()).isAfter(clock.instant())) {
                return RepositoryAccess.UNKNOWN;
            }
        } catch (java.time.DateTimeException ex) {
            return RepositoryAccess.UNKNOWN;
        }
        var repositories = payload.path("repositories");
        if (!repositories.isArray()) return RepositoryAccess.UNKNOWN;
        if (repositories.size() == 0) return RepositoryAccess.ABSENT;
        if (repositories.size() != 1) return RepositoryAccess.UNKNOWN;
        var reportedId = repositories.path(0).path("id");
        if (!reportedId.isIntegralNumber() || !reportedId.canConvertToLong()) {
            return RepositoryAccess.UNKNOWN;
        }
        return reportedId.longValue() == repositoryId ? RepositoryAccess.PRESENT : RepositoryAccess.UNKNOWN;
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
