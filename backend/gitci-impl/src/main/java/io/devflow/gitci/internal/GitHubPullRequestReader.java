package io.devflow.gitci.internal;

import static io.devflow.gitci.api.TaskPullRequestDetailsResponse.Availability.*;
import static io.devflow.gitci.internal.GitHubAppTransport.Failure.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.gitci.api.TaskPullRequestDetailsResponse;
import io.devflow.gitci.api.TaskPullRequestDetailsResponse.Availability;
import io.devflow.gitci.api.TaskPullRequestDetailsResponse.Check;
import io.devflow.gitci.api.TaskPullRequestDetailsResponse.Reviewer;
import io.devflow.gitci.api.TaskPullRequestDetailsResponse.ReviewState;
import io.devflow.gitci.internal.GitHubAppTransport.Exchange;
import io.devflow.gitci.internal.GitHubAppTransport.ProviderFailure;
import io.devflow.gitci.internal.GitHubAppTransport.Reply;
import io.devflow.gitci.internal.TaskPullRequestService.RepositoryPullRequest;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class GitHubPullRequestReader {
    private static final Logger log = LoggerFactory.getLogger(GitHubPullRequestReader.class);
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 5;
    private static final Duration TOTAL = Duration.ofSeconds(8);
    private static final Duration REFRESH_AHEAD = Duration.ofMinutes(12);
    private static final long READ_NANOS = Duration.ofSeconds(3).toNanos();

    private final GitHubPullRequestAppProperties settings;
    private final GitHubAppInstallationTokens tokens;
    private final Exchange exchange;
    private final MeterRegistry metrics;
    private final GitHubAppTransport transport;
    private final Clock clock;
    private final Map<Long, Instant> installationCooldowns = new ConcurrentHashMap<>();
    private final Semaphore slots = new Semaphore(8);
    private final CircuitBreaker breaker = CircuitBreaker.of("github-pr-app", CircuitBreakerConfig.custom()
            .slidingWindowSize(20).minimumNumberOfCalls(8).failureRateThreshold(50)
            .waitDurationInOpenState(Duration.ofSeconds(30))
            .ignoreException(ex -> !(ex instanceof ProviderFailure failure) || failure.category() != TRANSIENT)
            .build());

    @Autowired
    GitHubPullRequestReader(GitHubPullRequestAppProperties settings, ObjectMapper json, MeterRegistry metrics) {
        this(settings, GitHubAppInstallationTokens.configured(settings, json), new GitHubAppTransport(json), metrics);
    }

    private GitHubPullRequestReader(GitHubPullRequestAppProperties settings, GitHubAppInstallationTokens tokens,
                                   GitHubAppTransport transport, MeterRegistry metrics) {
        this(settings, tokens, transport::exchange, metrics, Clock.systemUTC(), transport);
    }

    GitHubPullRequestReader(GitHubPullRequestAppProperties settings, GitHubAppInstallationTokens tokens,
                            Exchange exchange, MeterRegistry metrics) {
        this(settings, tokens, exchange, metrics, Clock.systemUTC());
    }

    GitHubPullRequestReader(GitHubPullRequestAppProperties settings, GitHubAppInstallationTokens tokens,
                            Exchange exchange, MeterRegistry metrics, Clock clock) {
        this(settings, tokens, exchange, metrics, clock, null);
    }

    private GitHubPullRequestReader(GitHubPullRequestAppProperties settings, GitHubAppInstallationTokens tokens,
                                   Exchange exchange, MeterRegistry metrics, Clock clock, GitHubAppTransport transport) {
        this.settings = settings;
        this.tokens = tokens;
        this.exchange = exchange;
        this.metrics = metrics;
        this.transport = transport;
        this.clock = clock;
    }

    @PreDestroy
    void close() {
        if (transport != null) {
            transport.close();
        }
    }

    /**
     * Fetches the installation tokens before a user needs them. A read behind the gateway has about two seconds, which
     * is too short for the token exchange and the pull request together.
     */
    @Scheduled(fixedDelayString = "${devflow.gitci.github-app.token-refresh-ms:300000}")
    void scheduleTokenRefresh() {
        if (settings.isEnabled() && !settings.getBindings().isEmpty()) {
            // The jobs share one thread, and GitHub may be slow.
            Thread.startVirtualThread(this::refreshTokens);
        }
    }

    void refreshTokens() {
        for (var binding : Set.copyOf(settings.getBindings().values())) {
            long deadline = System.nanoTime() + TOTAL.toNanos();
            try {
                tokens.refreshAhead(binding,
                        (path, jwt, body) -> request(binding, "token", path, jwt, body, deadline), REFRESH_AHEAD);
            } catch (ProviderFailure ex) {
                log.warn("GitHub App token refresh failed; category={}", ex.category());
            }
        }
    }

    /** The caller's own limits: no exchange outlasts {@code until} or starts once the repository is disconnected. */
    record CallLimit(Instant until, BooleanSupplier connected) {}

    TaskPullRequestDetailsResponse read(UUID workspaceId, UUID taskId, UUID prId, RepositoryPullRequest target,
                                        CallLimit limit) {
        long start = System.nanoTime();
        var binding = settings.getBindings().get(target.repositoryId());
        String repo = GitHubUrlBuilder.normalizeRepositoryBase(target.repositoryUrl());
        if (!settings.isEnabled() || binding == null
                || !Long.toString(binding.repositoryId()).equals(target.remoteRepositoryId())) {
            record("details", "not_configured", start);
            return empty(workspaceId, taskId, prId, NOT_CONFIGURED);
        }
        if (repo == null || target.prNumber() <= 0) {
            record("details", "invalid", start);
            return empty(workspaceId, taskId, prId, UNAVAILABLE);
        }
        if (!slots.tryAcquire()) {
            record("details", "busy", start);
            return empty(workspaceId, taskId, prId, UNAVAILABLE);
        }
        String outcome = "unavailable";
        Duration left = Duration.between(Instant.now(), limit.until());
        long deadline = start + (left.compareTo(TOTAL) < 0 ? left : TOTAL).toNanos();
        try {
            long installationId = binding.installationId();
            requireQuota(installationId);
            ProviderRequest request = (operation, path, credential, body) -> {
                requireConnected(limit.connected(), deadline);
                return request(binding, operation, path, credential, body, deadline);
            };
            String token = tokens.token(binding,
                    (path, jwt, body) -> request.call("token", path, jwt, body),
                    () -> deadline - System.nanoTime());
            String repoPath = "/repos" + repo.substring("https://github.com".length());
            String prPath = repoPath + "/pulls/" + target.prNumber();
            JsonNode metadata = metadata(prPath, token, deadline, request);
            if (positiveId(metadata.path("number")) != target.prNumber()
                    || positiveId(metadata.at("/base/repo/id")) != binding.repositoryId()) {
                throw new ProviderFailure(INVALID);
            }
            String sha = requiredText(metadata.at("/head/sha"));
            if (!GitHubUrlBuilder.isValidSha(sha)) {
                throw new ProviderFailure(INVALID);
            }
            var reviews = source("reviews", () -> reviewers(prPath, token, metadata.path("requested_reviewers"), request));
            JsonNode headRepo = metadata.at("/head/repo/id");
            var checks = Source.<Check>unavailable();
            if (headRepo.isIntegralNumber() && headRepo.canConvertToLong()
                    && headRepo.longValue() == binding.repositoryId()) {
                checks = source("checks", () -> checks(repoPath, repo, sha, token, request));
            } else {
                record("checks", "unsupported_head", System.nanoTime());
            }
            if (reviews.availability() == AVAILABLE && checks.availability() == AVAILABLE) {
                outcome = "available";
            } else if (reviews.availability() == AVAILABLE || checks.availability() == AVAILABLE) {
                outcome = "partial";
            }
            return new TaskPullRequestDetailsResponse(workspaceId, taskId, prId, sha,
                    reviews.availability(), checks.availability(), reviews.rows(), checks.rows());
        } catch (ProviderFailure ex) {
            log.debug("GitHub PR details unavailable; category={}", ex.category());
            return empty(workspaceId, taskId, prId, UNAVAILABLE);
        } finally {
            slots.release();
            record("details", outcome, start);
        }
    }

    /** The lookup may wait for a database connection, so it runs apart and gets no more than the time left. */
    private static void requireConnected(BooleanSupplier connected, long deadline) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw new ProviderFailure(BUDGET);
        }
        var lookup = new FutureTask<>(connected::getAsBoolean);
        Thread.ofVirtual().start(lookup);
        try {
            if (!lookup.get(remaining, TimeUnit.NANOSECONDS)) {
                throw new ProviderFailure(REJECTED);
            }
        } catch (TimeoutException late) {
            throw new ProviderFailure(BUDGET);
        } catch (ExecutionException unknown) {
            throw new ProviderFailure(REJECTED);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ProviderFailure(INTERRUPTED);
        } finally {
            lookup.cancel(true);
        }
    }

    private JsonNode metadata(String path, String token, long deadline, ProviderRequest request) {
        try {
            return request.call("metadata", path, token, null).payload();
        } catch (ProviderFailure ex) {
            if (ex.category() != TRANSIENT) {
                throw ex;
            }
            long backoff = TimeUnit.MILLISECONDS.toNanos(ThreadLocalRandom.current().nextLong(75, 151));
            if (deadline - System.nanoTime() <= backoff) {
                throw new ProviderFailure(BUDGET);
            }
            try {
                TimeUnit.NANOSECONDS.sleep(backoff);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new ProviderFailure(INTERRUPTED);
            }
            return request.call("metadata", path, token, null).payload();
        }
    }

    private List<Reviewer> reviewers(String prPath, String token, JsonNode requested, ProviderRequest request) {
        if (!requested.isArray() || requested.size() > PAGE_SIZE * MAX_PAGES) {
            throw new ProviderFailure(INVALID);
        }
        List<Vote> votes = new ArrayList<>();
        pages("review_page", prPath + "/reviews?", token, null, request, review -> {
            String status = requiredText(review.path("state"));
            if ("PENDING".equals(status) || "COMMENTED".equals(status)) {
                return;
            }
            if (!List.of("APPROVED", "CHANGES_REQUESTED", "DISMISSED").contains(status)) {
                throw new ProviderFailure(INVALID);
            }
            var user = review.path("user");
            votes.add(new Vote(positiveId(review.path("id")), timestamp(review.path("submitted_at")),
                    positiveId(user.path("id")), login(user), status));
        });
        votes.sort(Comparator.comparing(Vote::submittedAt).thenComparingLong(Vote::id));
        Map<Long, Reviewer> effective = new HashMap<>();
        for (Vote vote : votes) {
            if ("DISMISSED".equals(vote.status())) {
                effective.remove(vote.userId());
            } else {
                effective.put(vote.userId(), new Reviewer(vote.login(), ReviewState.valueOf(vote.status())));
            }
        }
        for (JsonNode user : requested) {
            effective.put(positiveId(user.path("id")), new Reviewer(login(user), ReviewState.PENDING));
        }
        return effective.entrySet().stream().sorted(Comparator
                .<Map.Entry<Long, Reviewer>, String>comparing(entry -> entry.getValue().login(), String.CASE_INSENSITIVE_ORDER)
                .thenComparingLong(Map.Entry::getKey)).map(Map.Entry::getValue).toList();
    }

    private List<Check> checks(String repoPath, String repo, String sha, String token, ProviderRequest request) {
        List<Check> checks = new ArrayList<>();
        var seen = new HashSet<Long>();
        pages("check_page", repoPath + "/commits/" + sha + "/check-runs?filter=latest&", token,
                "check_runs", request, run -> {
                    long numericId = positiveId(run.path("id"));
                    if (!sha.equals(requiredText(run.path("head_sha"))) || !seen.add(numericId)) {
                        throw new ProviderFailure(INVALID);
                    }
                    String id = Long.toString(numericId);
                    boolean actions = "github-actions".equals(run.at("/app/slug").textValue())
                            && "github".equals(run.at("/app/owner/login").textValue());
                    String status = label(run.path("status"), 32);
                    JsonNode conclusion = run.path("conclusion");
                    checks.add(new Check(id, label(run.path("name"), 255), status,
                            conclusion.isNull() || conclusion.isMissingNode() ? null : label(conclusion, 32),
                            duration(run), actions ? GitHubCheckLinks.job(run.path("details_url").textValue(), repo, id) : null,
                            GitHubCheckLinks.check(run.path("html_url").textValue(), repo, id)));
                });
        return checks;
    }

    private void pages(String endpoint, String path, String token, String arrayField,
                       ProviderRequest request, Consumer<JsonNode> consume) {
        int fetched = 0;
        for (int page = 1; page <= MAX_PAGES; page++) {
            Reply reply = request.call(endpoint, path + "per_page=" + PAGE_SIZE + "&page=" + page, token, null);
            JsonNode rows = arrayField == null ? reply.payload() : reply.payload().path(arrayField);
            if (!rows.isArray() || rows.size() > PAGE_SIZE) {
                throw new ProviderFailure(INVALID);
            }
            fetched += rows.size();
            if (arrayField != null) {
                JsonNode total = reply.payload().path("total_count");
                if (!total.isIntegralNumber() || !total.canConvertToInt() || total.intValue() > MAX_PAGES * PAGE_SIZE
                        || total.intValue() < fetched || (!reply.hasNext() && total.intValue() != fetched)) {
                    throw new ProviderFailure(INVALID);
                }
            }
            rows.forEach(consume);
            if (!reply.hasNext()) {
                return;
            }
        }
        throw new ProviderFailure(INVALID);
    }

    private void requireQuota(long installationId) {
        Instant until = installationCooldowns.get(installationId);
        if (until != null && until.isAfter(clock.instant())) {
            throw new ProviderFailure(COOLDOWN);
        }
    }

    private Reply request(GitHubPullRequestAppProperties.Binding binding, String endpoint, String path,
                          String token, String body, long deadline) {
        long installationId = binding.installationId();
        long start = System.nanoTime();
        String result = "invalid";
        try {
            requireQuota(installationId);
            long nanos = Math.min(READ_NANOS, deadline - start);
            if (nanos <= 0) {
                throw new ProviderFailure(BUDGET);
            }
            Reply reply = breaker.executeSupplier(() -> {
                try {
                    return exchange.exchange(path, token, body, Duration.ofNanos(nanos));
                } catch (ProviderFailure ex) {
                    if (ex.category() == UNAUTHORIZED && body == null) {
                        tokens.invalidate(binding, token);
                    }
                    if (ex.category() == QUOTA) {
                        Instant retryAt = ex.retryAt() == null ? clock.instant().plusSeconds(60) : ex.retryAt();
                        installationCooldowns.merge(installationId, retryAt,
                                (current, next) -> current.isAfter(next) ? current : next);
                    }
                    throw ex;
                } catch (IOException ex) {
                    throw new ProviderFailure(TRANSIENT);
                }
            });
            result = "success";
            return reply;
        } catch (CallNotPermittedException ex) {
            result = "circuit_open";
            throw new ProviderFailure(CIRCUIT_OPEN);
        } catch (ProviderFailure ex) {
            result = ex.category().name().toLowerCase(java.util.Locale.ROOT);
            throw ex;
        } finally {
            record(endpoint, result, start);
        }
    }

    @FunctionalInterface
    private interface ProviderRequest {
        Reply call(String operation, String path, String credential, String body);
    }

    private <T> Source<T> source(String name, Supplier<List<T>> load) {
        long start = System.nanoTime();
        String outcome = "available";
        try {
            return new Source<>(AVAILABLE, load.get());
        } catch (ProviderFailure ex) {
            outcome = ex.category().name().toLowerCase(java.util.Locale.ROOT);
            log.debug("GitHub PR source unavailable; source={} category={}", name, ex.category());
            return Source.unavailable();
        } finally {
            record(name, outcome, start);
        }
    }

    private void record(String operation, String outcome, long start) {
        metrics.timer("devflow.gitci.pr_app.duration", "operation", operation, "outcome", outcome)
                .record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
    }

    private static long positiveId(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() <= 0) {
            throw new ProviderFailure(INVALID);
        }
        return node.longValue();
    }

    private static String requiredText(JsonNode node) {
        if (!node.isTextual() || node.textValue().isBlank()) {
            throw new ProviderFailure(INVALID);
        }
        return node.textValue();
    }

    private static String label(JsonNode node, int max) {
        String text = GitHubUrlBuilder.sanitizeInlineText(requiredText(node), max);
        if (text.isBlank()) {
            throw new ProviderFailure(INVALID);
        }
        return text;
    }

    private static String login(JsonNode user) {
        String login = requiredText(user.path("login"));
        if (!login.matches("[A-Za-z0-9][A-Za-z0-9-]{0,63}(?:\\[bot\\])?")) {
            throw new ProviderFailure(INVALID);
        }
        return login;
    }

    private static Instant timestamp(JsonNode node) {
        try {
            return Instant.parse(requiredText(node));
        } catch (java.time.DateTimeException ex) {
            throw new ProviderFailure(INVALID);
        }
    }

    private static Long duration(JsonNode node) {
        try {
            Instant start = timestamp(node.path("started_at"));
            Instant end = timestamp(node.path("completed_at"));
            return end.isBefore(start) ? null : Duration.between(start, end).toMillis();
        } catch (ProviderFailure | ArithmeticException ex) {
            return null;
        }
    }

    private static TaskPullRequestDetailsResponse empty(UUID workspaceId, UUID taskId, UUID prId, Availability state) {
        return new TaskPullRequestDetailsResponse(workspaceId, taskId, prId, null, state, state, List.of(), List.of());
    }

    private record Vote(long id, Instant submittedAt, long userId, String login, String status) {}

    private record Source<T>(Availability availability, List<T> rows) {
        static <T> Source<T> unavailable() {
            return new Source<>(UNAVAILABLE, List.of());
        }
    }
}
