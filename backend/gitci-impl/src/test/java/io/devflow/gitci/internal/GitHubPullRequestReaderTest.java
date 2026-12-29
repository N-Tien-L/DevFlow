package io.devflow.gitci.internal;

import static io.devflow.gitci.api.TaskPullRequestDetailsResponse.Availability.*;
import static io.devflow.gitci.api.TaskPullRequestDetailsResponse.ReviewState.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.gitci.api.TaskPullRequestDetailsResponse.Reviewer;
import io.devflow.gitci.internal.GitHubAppTransport.Reply;
import io.devflow.gitci.internal.GitHubAppTransport.Failure;
import io.devflow.gitci.internal.GitHubAppTransport.ProviderFailure;
import io.devflow.gitci.internal.TaskPullRequestService.RepositoryPullRequest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GitHubPullRequestReaderTest {
    private static final String SHA = "a".repeat(40);
    private static final String REPO = "https://github.com/acme/dev";
    private static final Instant NOW = Instant.parse("2026-12-12T10:00:00Z");
    private static final GitHubPullRequestReader.CallLimit OPEN =
            new GitHubPullRequestReader.CallLimit(Instant.MAX, () -> true);
    private final UUID repoId = UUID.randomUUID();
    private final ObjectMapper json = new ObjectMapper();
    private final List<String> paths = new ArrayList<>();

    @Test
    void readsCurrentHeadAndReducesReviewsAndVerifiedCheckLinks() throws Exception {
        var reader = reader(81, 81, false);
        var response = reader.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target("81"), OPEN);
        assertThat(response.headSha()).isEqualTo(SHA);
        assertThat(response.reviewAvailability()).isEqualTo(AVAILABLE);
        assertThat(response.reviewers()).containsExactly(new Reviewer("ana", APPROVED),
                new Reviewer("ben", CHANGES_REQUESTED), new Reviewer("cy", PENDING));
        assertThat(response.checksAvailability()).isEqualTo(AVAILABLE);
        assertThat(response.checks()).hasSize(3);
        assertThat(response.checks().get(0).durationMillis()).isEqualTo(2_000);
        assertThat(response.checks().get(0).logUrl()).isEqualTo(REPO + "/actions/runs/54/job/12");
        assertThat(response.checks().get(1).logUrl()).isNull();
        assertThat(response.checks().get(1).checkUrl()).isEqualTo(REPO + "/runs/13");
        assertThat(response.checks().get(2).durationMillis()).isNull();
        assertThat(paths).containsExactly("/app/installations/909/access_tokens", "/repos/acme/dev/pulls/5",
                "/repos/acme/dev/pulls/5/reviews?per_page=100&page=1",
                "/repos/acme/dev/commits/" + SHA + "/check-runs?filter=latest&per_page=100&page=1");
        reader.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target("81"), OPEN);
        assertThat(paths.stream().filter(path -> path.contains("access_tokens"))).hasSize(1);
    }

    @Test
    void bindingMismatchAndForkDoNotQueryCheckRuns() throws Exception {
        var reader = reader(81, 82, false);
        var mismatch = reader.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target("82"), OPEN);
        assertThat(mismatch.reviewAvailability()).isEqualTo(NOT_CONFIGURED);
        assertThat(paths).isEmpty();
        var fork = reader.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target("81"), OPEN);
        assertThat(fork.reviewAvailability()).isEqualTo(AVAILABLE);
        assertThat(fork.checksAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(paths).noneMatch(path -> path.contains("check-runs"));
    }

    @Test
    void fivePagesWithAnotherLinkMakeOnlyReviewsUnavailable() throws Exception {
        var result = reader(81, 81, true)
                .read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target("81"), OPEN);
        assertThat(result.reviewAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(result.reviewers()).isEmpty();
        assertThat(result.checksAvailability()).isEqualTo(AVAILABLE);
        assertThat(paths.stream().filter(path -> path.contains("/reviews?"))).hasSize(5);
    }

    @Test
    void retriesTransientMetadataOnceAndRejectsAnUnverifiedBaseRepository() throws Exception {
        var reader = reader(82, 81, false, Failure.TRANSIENT);
        var result = reader.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target("81"), OPEN);
        assertThat(result.reviewAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(result.checksAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(result.headSha()).isNull();
        assertThat(paths).containsExactly("/app/installations/909/access_tokens",
                "/repos/acme/dev/pulls/5", "/repos/acme/dev/pulls/5");
    }

    @Test
    void invalidInstallationTokenIsReplacedOnNextRead() throws Exception {
        var reader = reader(81, 81, false, Failure.UNAUTHORIZED);
        var first = reader.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target("81"), OPEN);
        assertThat(first.reviewAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(paths).hasSize(2);

        var second = reader.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target("81"), OPEN);
        assertThat(second.reviewAvailability()).isEqualTo(AVAILABLE);
        assertThat(paths.get(2)).isEqualTo("/app/installations/909/access_tokens");
    }

    @Test
    void aReadNeedsNoTokenExchangeAfterTheScheduledRefresh() throws Exception {
        var reader = reader(81, 81, false);
        reader.refreshTokens();
        reader.refreshTokens();
        assertThat(paths).containsExactly("/app/installations/909/access_tokens");

        reader.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target("81"), OPEN);
        assertThat(paths.get(1)).endsWith("/pulls/5");
        assertThat(paths).filteredOn(path -> path.endsWith("/access_tokens")).hasSize(1);
    }

    @Test
    void stopsCallingGitHubOnceTheRepositoryIsDisconnected() throws Exception {
        var limit = new GitHubPullRequestReader.CallLimit(Instant.MAX, () -> paths.size() < 2);
        var result = reader(81, 81, false)
                .read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target("81"), limit);
        assertThat(result.reviewAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(result.checksAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(paths).containsExactly("/app/installations/909/access_tokens", "/repos/acme/dev/pulls/5");
    }

    @Test
    void neverOutlastsTheCallersDeadline() throws Exception {
        var expired = new GitHubPullRequestReader.CallLimit(Instant.now().minusMillis(1), () -> true);
        assertThat(reader(81, 81, false).read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                target("81"), expired).headSha()).isNull();
        assertThat(paths).isEmpty();

        var settings = new GitHubPullRequestAppProperties();
        settings.setEnabled(true);
        settings.setBindings(Map.of(repoId, new GitHubPullRequestAppProperties.Binding(81, 909)));
        var tokens = new GitHubAppInstallationTokens("17",
                KeyPairGenerator.getInstance("RSA").generateKeyPair().getPrivate(), Clock.fixed(NOW, ZoneOffset.UTC), json);
        var timeouts = new ArrayList<java.time.Duration>();
        var slow = new GitHubPullRequestReader(settings, tokens, (path, credential, body, timeout) -> {
            timeouts.add(timeout);
            java.util.concurrent.locks.LockSupport.parkNanos(timeout.plusMillis(20).toNanos());
            return reply("{\"token\":\"slow\",\"expires_at\":\"2026-12-12T11:00:00Z\"}");
        }, new SimpleMeterRegistry());
        slow.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target("81"),
                new GitHubPullRequestReader.CallLimit(Instant.now().plusMillis(300), () -> true));
        assertThat(timeouts).singleElement().satisfies(timeout ->
                assertThat(timeout).isLessThanOrEqualTo(java.time.Duration.ofMillis(300)));
    }

    @Test
    void boundsTheConnectionLookupAndSkipsItOnceTheDeadlinePassed() throws Exception {
        var lookups = new java.util.concurrent.atomic.AtomicInteger();
        var reader = reader(81, 81, false);
        long start = System.nanoTime();
        var stuck = reader.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target("81"),
                new GitHubPullRequestReader.CallLimit(Instant.now().plusMillis(200), () -> {
                    lookups.incrementAndGet();
                    try {
                        Thread.sleep(10_000);
                    } catch (InterruptedException cancelled) {
                        Thread.currentThread().interrupt();
                    }
                    return true;
                }));
        assertThat(stuck.headSha()).isNull();
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - start)).isLessThan(java.time.Duration.ofSeconds(5));
        assertThat(paths).isEmpty();
        assertThat(lookups).hasValue(1);

        // The lookup before the reviews uses up the budget, so the checks start neither a lookup nor a call.
        lookups.set(0);
        var late = reader.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target("81"),
                new GitHubPullRequestReader.CallLimit(Instant.now().plusSeconds(2), () -> {
                    if (lookups.incrementAndGet() == 3) {
                        try {
                            Thread.sleep(10_000);
                        } catch (InterruptedException cancelled) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return true;
                }));
        assertThat(late.headSha()).isEqualTo(SHA);
        assertThat(late.reviewAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(late.checksAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(lookups).hasValue(3);
        assertThat(paths).hasSize(2);
    }

    @Test
    void doesNotRetryRejectedMetadataOrFetchEitherSource() throws Exception {
        var result = reader(81, 81, false, Failure.REJECTED)
                .read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target("81"), OPEN);
        assertThat(result.reviewAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(result.checksAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(paths).containsExactly("/app/installations/909/access_tokens", "/repos/acme/dev/pulls/5");
    }

    @Test
    void cooldownSkipsOtherSourcesAndBindingsUntilTheInstallationCanReadAgain() throws Exception {
        var first = target("81");
        var second = new RepositoryPullRequest(UUID.randomUUID(), "82", REPO, 5);
        var separate = new RepositoryPullRequest(UUID.randomUUID(), "83", REPO, 5);
        var settings = new GitHubPullRequestAppProperties();
        settings.setEnabled(true);
        settings.setBindings(Map.of(first.repositoryId(), new GitHubPullRequestAppProperties.Binding(81, 909),
                second.repositoryId(), new GitHubPullRequestAppProperties.Binding(82, 909),
                separate.repositoryId(), new GitHubPullRequestAppProperties.Binding(83, 910)));
        var now = new java.util.concurrent.atomic.AtomicReference<>(NOW);
        Clock clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        var key = KeyPairGenerator.getInstance("RSA").generateKeyPair().getPrivate();
        var tokens = new GitHubAppInstallationTokens("17", key, clock, json);
        var reader = new GitHubPullRequestReader(settings, tokens, (path, credential, body, timeout) -> {
            paths.add(path);
            if (body != null) {
                long id = json.readTree(body).path("repository_ids").get(0).longValue();
                return reply("{\"token\":\"fixture-" + id + "\",\"expires_at\":\"2026-12-12T11:00:00Z\"}");
            }
            if (path.contains("/reviews?")) {
                if ("fixture-81".equals(credential) && now.get().equals(NOW)) {
                    throw new ProviderFailure(Failure.QUOTA, NOW.plusSeconds(90));
                }
                return reply("[]");
            }
            if (path.contains("/check-runs?")) {
                if ("fixture-83".equals(credential)) throw new ProviderFailure(Failure.QUOTA, now.get().plusSeconds(90));
                return reply("{\"total_count\":0,\"check_runs\":[]}");
            }
            long id = Long.parseLong(credential.substring("fixture-".length()));
            return reply("""
                    {"number":5,"base":{"repo":{"id":%1$d}},"head":{"sha":"%2$s","repo":{"id":%1$d}},
                     "requested_reviewers":[]}
                    """.formatted(id, SHA));
        }, new SimpleMeterRegistry(), clock);
        var result = reader.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), first, OPEN);
        assertThat(result.reviewAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(result.checksAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(paths).hasSize(3).noneMatch(path -> path.contains("/check-runs?"));
        now.set(NOW.plusSeconds(89));
        for (var target : List.of(first, second)) {
            assertThat(reader.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target, OPEN).headSha()).isNull();
        }
        assertThat(paths).hasSize(3);
        var otherResult = reader.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), separate, OPEN);
        assertThat(otherResult.reviewAvailability()).isEqualTo(AVAILABLE);
        assertThat(otherResult.checksAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(paths).hasSize(7);
        now.set(NOW.plusSeconds(90));
        var recovered = reader.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), second, OPEN);
        assertThat(recovered.reviewAvailability()).isEqualTo(AVAILABLE);
        assertThat(recovered.checksAvailability()).isEqualTo(AVAILABLE);
        assertThat(paths).hasSize(11);
    }

    @Test
    void rejectsJobAndCheckLinksOutsideTheExactRepositoryAndIdentity() {
        for (String link : List.of("https://github.com:443/acme/dev/actions/runs/54/job/12",
                REPO + "/actions/runs/54/job/13", REPO + "/actions/runs/54/job/%31%32",
                REPO + "/actions/runs/54/job/12?extra", "https://github.com@other.com/acme/dev/runs/12",
                REPO + "/../dev/actions/runs/54/job/12", REPO + "/actions/runs/0/job/12",
                REPO + "/actions/runs/54/job/12#logs")) {
            assertThat(GitHubCheckLinks.job(link, REPO, "12")).as(link).isNull();
        }
        assertThat(GitHubCheckLinks.job(REPO + "/runs/54/jobs/12", REPO, "12")).isNotNull();
        assertThat(GitHubCheckLinks.check(REPO + "/runs/13", REPO, "12")).isNull();
    }

    private RepositoryPullRequest target(String remoteId) {
        return new RepositoryPullRequest(repoId, remoteId, REPO, 5);
    }

    private GitHubPullRequestReader reader(long base, long head, boolean hasMoreReviews) throws Exception {
        return reader(base, head, hasMoreReviews, null);
    }

    private GitHubPullRequestReader reader(long base, long head, boolean hasMoreReviews,
                                           Failure initialMetadataFailure) throws Exception {
        var key = KeyPairGenerator.getInstance("RSA").generateKeyPair().getPrivate();
        var properties = new GitHubPullRequestAppProperties();
        properties.setEnabled(true);
        properties.setBindings(Map.of(repoId, new GitHubPullRequestAppProperties.Binding(81, 909)));
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var tokens = new GitHubAppInstallationTokens("17", key, clock, json);
        return new GitHubPullRequestReader(properties, tokens, (path, credential, body, timeout) -> {
            paths.add(path);
            if (body != null) {
                var scope = json.readTree(body);
                assertThat(scope.path("repository_ids").toString()).isEqualTo("[81]");
                assertThat(scope.path("permissions").toString()).isEqualTo(
                        "{\"checks\":\"read\",\"pull_requests\":\"read\"}");
                return reply("{\"token\":\"fixture-token\",\"expires_at\":\"2026-12-12T11:00:00Z\"}");
            }
            if (path.contains("/reviews?")) {
                if (hasMoreReviews) return new Reply(json.createArrayNode(), true);
                return reply("""
                        [
                          {"id":1,"user":{"id":1,"login":"ana"},"state":"APPROVED","submitted_at":"2026-12-12T01:00:00Z"},
                          {"id":2,"user":{"id":1,"login":"ana"},"state":"COMMENTED","submitted_at":"2026-12-12T01:01:00Z"},
                          {"id":3,"user":{"id":2,"login":"ben"},"state":"CHANGES_REQUESTED","submitted_at":"2026-12-12T01:00:00Z"},
                          {"id":4,"user":{"id":3,"login":"cy"},"state":"APPROVED","submitted_at":"2026-12-12T01:00:00Z"},
                          {"id":5,"user":{"id":4,"login":"dee"},"state":"APPROVED","submitted_at":"2026-12-12T01:00:00Z"},
                          {"id":6,"user":{"id":4,"login":"dee"},"state":"DISMISSED","submitted_at":"2026-12-12T01:01:00Z"}
                        ]
                        """);
            }
            if (path.contains("check-runs")) {
                return reply("""
                        {"total_count":3,"check_runs":[
                          {"id":12,"name":"test","head_sha":"%s","status":"completed","conclusion":"success",
                           "started_at":"2026-12-12T01:00:00Z","completed_at":"2026-12-12T01:00:02Z",
                           "app":{"slug":"github-actions","owner":{"login":"github"}},
                           "details_url":"%s/actions/runs/54/job/12","html_url":"%s/runs/12"},
                          {"id":13,"name":"lint","head_sha":"%s","status":"completed","conclusion":"failure",
                           "details_url":"%s/actions/runs/54/job/13","html_url":"%s/runs/13"},
                          {"id":14,"name":"build","head_sha":"%s","status":"in_progress","conclusion":null}
                        ]}
                        """.formatted(SHA, REPO, REPO, SHA, REPO, REPO, SHA));
            }
            if (initialMetadataFailure != null && paths.size() == 2) {
                throw new ProviderFailure(initialMetadataFailure);
            }
            return reply("""
                    {"number":5,"base":{"repo":{"id":%d}},"head":{"sha":"%s","repo":{"id":%d}},
                     "requested_reviewers":[{"id":3,"login":"cy"}]}
                    """.formatted(base, SHA, head));
        }, new SimpleMeterRegistry());
    }

    private Reply reply(String body) throws java.io.IOException {
        return new Reply(json.readTree(body), false);
    }
}
