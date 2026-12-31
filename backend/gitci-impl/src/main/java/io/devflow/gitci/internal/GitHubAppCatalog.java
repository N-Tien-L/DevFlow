package io.devflow.gitci.internal;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.gitci.internal.GitHubAppOAuthService.Failure;
import io.devflow.gitci.internal.GitHubAppTransport.ProviderFailure;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Only fixed GitHub paths are fetched. Pagination never follows a provider-supplied URL. */
@Component
class GitHubAppCatalog implements AutoCloseable {
    record Installation(long id, String account) {}
    record Repository(long id, String name) {}
    private final long appId;
    private final GitHubAppTransport transport;
    private final GitHubAppTransport.Exchange exchange;
    private final Semaphore slots = new Semaphore(8);
    private final CircuitBreaker breaker = CircuitBreaker.of("github-app-selection", CircuitBreakerConfig.custom()
            .slidingWindowSize(12).minimumNumberOfCalls(6).waitDurationInOpenState(Duration.ofSeconds(30))
            .ignoreException(e -> e instanceof Failure f && f.status < 500).build());

    @Autowired
    GitHubAppCatalog(@Value("${devflow.gitci.github-app.app-id:0}") long appId) {
        this.appId = appId;
        this.transport = new GitHubAppTransport(new ObjectMapper(JsonFactory.builder()
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32).maxStringLength(65536).build())
                .build()));
        this.exchange = transport::exchange;
    }

    GitHubAppCatalog(long appId, GitHubAppTransport.Exchange exchange) {
        this.appId = appId;
        this.transport = null;
        this.exchange = exchange;
    }

    @Override public void close() { if (transport != null) transport.close(); }

    List<Installation> installations(String token) {
        return installations(token, deadline());
    }

    private List<Installation> installations(String token, long deadline) {
        var result = new ArrayList<Installation>();
        for (var row : pages("/user/installations", "installations", token, deadline)) {
            if (positive(row, "app_id") != appId || !row.path("suspended_at").isNull()) continue;
            String login = row.path("account").path("login").textValue();
            if (login == null || !login.matches("[a-zA-Z0-9-]{1,100}")) throw invalid();
            result.add(new Installation(positive(row, "id"), login));
        }
        return List.copyOf(result);
    }

    List<Repository> repositories(String token, long installation) {
        return repositories(token, installation, deadline());
    }

    private List<Repository> repositories(String token, long installation, long deadline) {
        if (installations(token, deadline).stream().noneMatch(i -> i.id == installation)) throw Failure.denied();
        var result = new ArrayList<Repository>();
        for (var row : pages("/user/installations/" + installation + "/repositories", "repositories", token, deadline)) {
            if (!admin(row)) continue;
            result.add(new Repository(positive(row, "id"), canonical(row)));
        }
        return List.copyOf(result);
    }

    Repository verify(String token, long installation, long remote) {
        long deadline = deadline();
        var choice = repositories(token, installation, deadline).stream().filter(r -> r.id == remote)
                .findFirst().orElseThrow(Failure::denied);
        JsonNode row = read("/repos/" + choice.name, token, deadline).payload();
        if (positive(row, "id") != remote || !admin(row) || !canonical(row).equals(choice.name)) throw Failure.denied();
        return choice;
    }

    /** Recheck the user's access intersection with the App using only repository metadata reads. */
    void verifyDraftWrite(String token, long installation, long remote, String expectedName) {
        long deadline = deadline();
        if (appId <= 0 || pages("/user/installations", "installations", token, deadline).stream().noneMatch(row ->
                positive(row, "id") == installation && positive(row, "app_id") == appId
                        && row.path("suspended_at").isNull()
                        && "write".equals(row.path("permissions").path("contents").textValue())
                        && "write".equals(row.path("permissions").path("pull_requests").textValue()))) {
            throw Failure.denied();
        }
        var choice = pages("/user/installations/" + installation + "/repositories", "repositories", token, deadline)
                .stream().filter(row -> positive(row, "id") == remote)
                .findFirst().orElseThrow(Failure::denied);
        String name = canonical(choice);
        if (!name.equals(expectedName) || !canPush(choice)) throw Failure.denied();

        JsonNode current = read("/repos/" + name, token, deadline).payload();
        if (positive(current, "id") != remote || !canonical(current).equals(name) || !canPush(current)
                || !explicitlyFalse(current.path("archived")) || !explicitlyFalse(current.path("disabled"))
                || !explicitlyFalse(current.path("fork"))) {
            throw Failure.denied();
        }
    }

    private static boolean canPush(JsonNode row) {
        JsonNode push = row.path("permissions").path("push");
        return push.isBoolean() && push.booleanValue();
    }

    private static boolean explicitlyFalse(JsonNode node) {
        return node.isBoolean() && !node.booleanValue();
    }

    private static boolean admin(JsonNode row) {
        JsonNode allowed = row.path("permissions").path("admin");
        return allowed.isBoolean() && allowed.booleanValue();
    }

    private static String canonical(JsonNode row) {
        String name = row.path("full_name").textValue();
        if (name == null) throw invalid();
        try {
            return GitHubRepositoryOnboardingService.normalizeRepository(name);
        } catch (GitCiReadException unsafe) {
            throw invalid();
        }
    }

    private static long positive(JsonNode row, String name) {
        JsonNode value = row.path(name);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) throw invalid();
        return value.longValue();
    }

    private List<JsonNode> pages(String path, String field, String token, long deadline) {
        var rows = new ArrayList<JsonNode>();
        for (int page = 1; page <= 5; page++) {
            var reply = read(path + "?per_page=100&page=" + page, token, deadline);
            JsonNode array = reply.payload().path(field);
            if (!array.isArray() || array.size() > 100) throw invalid();
            array.forEach(rows::add);
            if (!reply.hasNext()) return rows;
        }
        throw new Failure(422, "GITHUB_APP_SELECTION_LIMIT", 0);
    }

    private GitHubAppTransport.Reply read(String path, String token, long deadline) {
        if (!slots.tryAcquire()) throw busy();
        try {
            return breaker.executeSupplier(() -> fetch(path, token, deadline));
        } catch (io.github.resilience4j.circuitbreaker.CallNotPermittedException open) {
            throw busy();
        } finally {
            slots.release();
        }
    }

    private GitHubAppTransport.Reply fetch(String path, String token, long deadline) {
        for (int attempt = 0; attempt < 2; attempt++) {
            long budget = deadline - System.nanoTime();
            if (budget <= 0) throw busy();
            try {
                return exchange.exchange(path, token, null, Duration.ofNanos(Math.min(budget, 2_000_000_000L)));
            } catch (ProviderFailure ex) {
                switch (ex.category()) {
                    case QUOTA -> {
                        long seconds = ex.retryAt() == null ? 60 : Duration.between(Instant.now(), ex.retryAt()).toSeconds();
                        throw new Failure(429, "GITHUB_APP_RATE_LIMITED", (int) Math.clamp(seconds, 1L, 3600L));
                    }
                    case UNAUTHORIZED, REJECTED -> throw Failure.denied();
                    case INVALID -> throw invalid();
                    case TRANSIENT -> { if (attempt > 0) throw busy(); }
                    default -> throw busy();
                }
            } catch (IOException ex) {
                if (attempt > 0) throw busy();
            }
            try {
                Thread.sleep(ThreadLocalRandom.current().nextLong(40, 120));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw busy();
            }
        }
        throw busy();
    }

    private static long deadline() { return System.nanoTime() + 6_000_000_000L; }
    private static Failure busy() { return new Failure(503, "GITHUB_APP_UNAVAILABLE", 10); }
    private static Failure invalid() { return new Failure(502, "GITHUB_APP_RESPONSE_INVALID", 0); }
}
