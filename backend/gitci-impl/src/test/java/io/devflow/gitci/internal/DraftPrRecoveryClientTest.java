package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DraftPrRecoveryClientTest {
    private static final String TOKEN = "scoped-provider-token";
    private static final String REPO = "org/repo";
    private static final String BASE_BRANCH = "main";
    private static final String BASE_SHA = "1".repeat(40);
    private static final String BASE_TREE = "2".repeat(40);
    private static final String EXPECTED_TREE = "3".repeat(40);
    private static final String COMMIT_SHA = "4".repeat(40);
    private static final String OTHER_SHA = "9".repeat(40);
    private static final long REMOTE_ID = 456L;
    private static final UUID OPERATION_ID =
            UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID PREVIEW_ID =
            UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID WORKSPACE_ID =
            UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID REPOSITORY_ID =
            UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID TASK_ID =
            UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final UUID ACTOR_ID =
            UUID.fromString("66666666-6666-6666-6666-666666666666");
    private static final UUID PIPELINE_ID =
            UUID.fromString("77777777-7777-7777-7777-777777777777");
    private static final UUID BOARD_ID =
            UUID.fromString("88888888-8888-8888-8888-888888888888");
    private static final UUID GRANT_ID =
            UUID.fromString("99999999-9999-9999-9999-999999999999");
    private static final Instant CREATED = Instant.parse("2026-12-20T00:05:00Z");
    private static final Instant EXPIRES = Instant.parse("2026-12-20T00:10:00Z");

    @Test
    void verifiesSingleClosedDraftPullRequestAcrossBoundedPages() throws Exception {
        Script script = new Script();
        addCore(script, EXPECTED_TREE, COMMIT_SHA, exactHeadRefs(COMMIT_SHA));
        script.ok(pullsPath(1), "[]", true);
        script.ok(pullsPath(2), "[" + prJson(17, "closed", true, COMMIT_SHA) + "]", false);

        DraftPrReconciliation.Observation observation = client(script).reconcile(
                scope(), TOKEN,
                operation(DraftPrOperation.Stage.PR_PENDING, EXPECTED_TREE, COMMIT_SHA, null),
                BASE_BRANCH);

        assertThat(observation)
                .isInstanceOfSatisfying(DraftPrReconciliation.VerifiedPullRequest.class, verified -> {
                    assertThat(verified.number()).isEqualTo(17L);
                    assertThat(verified.url()).isEqualTo("https://github.com/org/repo/pull/17");
                    assertThat(verified.toString()).doesNotContain(TOKEN).doesNotContain(verified.url());
                });
        assertThat(script.remaining()).isZero();
        assertThat(script.writes()).isZero();
    }

    @Test
    void doesNotReplayPendingPullRequestCreationWhenNoneIsObserved() throws Exception {
        Script script = new Script();
        addCore(script, EXPECTED_TREE, COMMIT_SHA, exactHeadRefs(COMMIT_SHA));
        script.ok(pullsPath(1), "[]");

        DraftPrReconciliation.Observation observation = client(script).reconcile(
                scope(), TOKEN,
                operation(DraftPrOperation.Stage.PR_PENDING, EXPECTED_TREE, COMMIT_SHA, null),
                BASE_BRANCH);

        assertConflict(observation, DraftPrReconciliation.Conflict.Reason.PULL_REQUEST_UNRESOLVED);
        assertThat(script.remaining()).isZero();
        assertThat(script.writes()).isZero();
    }

    @Test
    void rejectsConflictingHeadReference() throws Exception {
        Script script = new Script();
        addCore(script, EXPECTED_TREE, COMMIT_SHA, exactHeadRefs(OTHER_SHA));

        DraftPrReconciliation.Observation observation = client(script).reconcile(
                scope(), TOKEN,
                operation(DraftPrOperation.Stage.REF_PENDING, EXPECTED_TREE, COMMIT_SHA, null),
                BASE_BRANCH);

        assertConflict(observation, DraftPrReconciliation.Conflict.Reason.CONFLICTING_REFERENCE);
        assertThat(script.remaining()).isZero();
        assertThat(script.writes()).isZero();
    }

    @Test
    void rejectsChangedBaseBeforeAnyPullRequestLookup() throws Exception {
        Script script = new Script();
        script.ok("/repos/" + REPO, repositoryJson());
        script.ok("/repos/" + REPO + "/git/matching-refs/heads/" + BASE_BRANCH,
                baseRefs(OTHER_SHA));

        DraftPrReconciliation.Observation observation = client(script).reconcile(
                scope(), TOKEN,
                operation(DraftPrOperation.Stage.REF_PENDING, EXPECTED_TREE, COMMIT_SHA, null),
                BASE_BRANCH);

        assertConflict(observation, DraftPrReconciliation.Conflict.Reason.BASE_DRIFT);
        assertThat(script.remaining()).isZero();
        assertThat(script.writes()).isZero();
    }

    @Test
    void distinguishesProviderThrottlingFromConflict() throws Exception {
        Script script = new Script();
        addCore(script, EXPECTED_TREE, COMMIT_SHA, exactHeadRefs(COMMIT_SHA));
        script.failure(pullsPath(1), new GitHubAppTransport.ProviderFailure(
                GitHubAppTransport.Failure.QUOTA, Instant.now().plusSeconds(120)));

        assertThatThrownBy(() -> client(script).reconcile(
                scope(), TOKEN,
                operation(DraftPrOperation.Stage.REF_PENDING, EXPECTED_TREE, COMMIT_SHA, null),
                BASE_BRANCH))
                .isInstanceOfSatisfying(DraftPrPreviewException.class, failure -> {
                    assertThat(failure.status().value()).isEqualTo(429);
                    assertThat(failure.code()).isEqualTo("GITHUB_APP_RATE_LIMITED");
                    assertThat(failure.retryAfterSeconds()).isPositive();
                    assertThat(failure.getMessage()).doesNotContain(TOKEN);
                });
        assertThat(script.remaining()).isZero();
        assertThat(script.writes()).isZero();
    }

    @Test
    void failsClosedOnMalformedPullRequestListResponse() throws Exception {
        Script script = new Script();
        addCore(script, EXPECTED_TREE, COMMIT_SHA, exactHeadRefs(COMMIT_SHA));
        script.ok(pullsPath(1), "{}");

        DraftPrReconciliation.Observation observation = client(script).reconcile(
                scope(), TOKEN,
                operation(DraftPrOperation.Stage.PR_PENDING, EXPECTED_TREE, COMMIT_SHA, null),
                BASE_BRANCH);

        assertConflict(observation, DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
        assertThat(script.remaining()).isZero();
        assertThat(script.writes()).isZero();
    }

    @Test
    void reportsProvenCommitProgressWhenReferenceWasNotCreated() throws Exception {
        Script script = new Script();
        addCore(script, EXPECTED_TREE, COMMIT_SHA, "[]");
        script.ok(pullsPath(1), "[]");

        DraftPrReconciliation.Observation observation = client(script).reconcile(
                scope(), TOKEN,
                operation(DraftPrOperation.Stage.REF_PENDING, EXPECTED_TREE, COMMIT_SHA, null),
                BASE_BRANCH);

        assertThat(observation)
                .isInstanceOfSatisfying(DraftPrReconciliation.Progress.class, progress -> {
                    assertThat(progress.stage()).isEqualTo(DraftPrOperation.Stage.COMMIT_READY);
                    assertThat(progress.treeSha()).isEqualTo(EXPECTED_TREE);
                    assertThat(progress.commitSha()).isEqualTo(COMMIT_SHA);
                });
        assertThat(script.remaining()).isZero();
        assertThat(script.writes()).isZero();
    }

    @Test
    void failsClosedOnUnknownObservedCommit() throws Exception {
        Script script = new Script();
        addCore(script, EXPECTED_TREE, null, exactHeadRefs(OTHER_SHA));

        DraftPrReconciliation.Observation observation = client(script).reconcile(
                scope(), TOKEN,
                operation(DraftPrOperation.Stage.COMMIT_PENDING, EXPECTED_TREE, null, null),
                BASE_BRANCH);

        assertConflict(observation, DraftPrReconciliation.Conflict.Reason.UNKNOWN_COMMIT);
        assertThat(script.remaining()).isZero();
        assertThat(script.writes()).isZero();
    }

    @Test
    void rejectsNonDraftPullRequestOnInitialCreation() throws Exception {
        Script script = new Script();
        addCore(script, EXPECTED_TREE, COMMIT_SHA, exactHeadRefs(COMMIT_SHA));
        script.ok(pullsPath(1), "[" + prJson(17, "open", false, COMMIT_SHA) + "]");

        DraftPrReconciliation.Observation observation = client(script).reconcile(
                scope(), TOKEN,
                operation(DraftPrOperation.Stage.PR_PENDING, EXPECTED_TREE, COMMIT_SHA, null),
                BASE_BRANCH);

        assertConflict(observation, DraftPrReconciliation.Conflict.Reason.PULL_REQUEST_NOT_DRAFT);
        assertThat(script.remaining()).isZero();
        assertThat(script.writes()).isZero();
    }

    @Test
    void rejectsDuplicateMatchingPullRequests() throws Exception {
        Script script = new Script();
        addCore(script, EXPECTED_TREE, COMMIT_SHA, exactHeadRefs(COMMIT_SHA));
        script.ok(pullsPath(1), "[" + prJson(17, "open", true, COMMIT_SHA) + ","
                + prJson(18, "open", true, COMMIT_SHA) + "]");

        DraftPrReconciliation.Observation observation = client(script).reconcile(
                scope(), TOKEN,
                operation(DraftPrOperation.Stage.PR_PENDING, EXPECTED_TREE, COMMIT_SHA, null),
                BASE_BRANCH);

        assertConflict(observation, DraftPrReconciliation.Conflict.Reason.DUPLICATE_PULL_REQUEST);
        assertThat(script.remaining()).isZero();
        assertThat(script.writes()).isZero();
    }

    private static void assertConflict(DraftPrReconciliation.Observation observation,
            DraftPrReconciliation.Conflict.Reason reason) {
        assertThat(observation)
                .isInstanceOfSatisfying(DraftPrReconciliation.Conflict.class, conflict -> {
                    assertThat(conflict.reason()).isEqualTo(reason);
                    assertThat(conflict.toString()).doesNotContain(TOKEN);
                });
    }

    private static DraftPrRecoveryClient client(Script script) {
        return new DraftPrRecoveryClient(script.exchange());
    }

    private static void addCore(Script script, String treeSha, String commitSha,
            String headRefsJson) {
        script.ok("/repos/" + REPO, repositoryJson());
        script.ok("/repos/" + REPO + "/git/matching-refs/heads/" + BASE_BRANCH,
                baseRefs(BASE_SHA));
        script.ok("/repos/" + REPO + "/git/commits/" + BASE_SHA, baseCommitJson());
        if (treeSha != null) {
            script.ok("/repos/" + REPO + "/git/trees/" + treeSha,
                    "{\"sha\":\"" + treeSha + "\"}");
        }
        if (commitSha != null) {
            script.ok("/repos/" + REPO + "/git/commits/" + commitSha,
                    expectedCommitJson(commitSha, treeSha));
        }
        script.ok("/repos/" + REPO + "/git/matching-refs/heads/" + headBranch(), headRefsJson);
    }

    private static DraftPrAdmission.Scope scope() {
        return new DraftPrAdmission.Scope(ACTOR_ID, WORKSPACE_ID, BOARD_ID, TASK_ID,
                PIPELINE_ID, "789", 2, "f".repeat(40), REPOSITORY_ID, REMOTE_ID, 123L,
                REPO, 1L, 1L, GRANT_ID, EXPIRES);
    }

    private static DraftPrOperation.Status operation(DraftPrOperation.Stage stage,
            String treeSha, String commitSha, Long prNumber) {
        return new DraftPrOperation.Status(OPERATION_ID, PREVIEW_ID, WORKSPACE_ID,
                REPOSITORY_ID, TASK_ID, ACTOR_ID, 1L, BASE_SHA, treeSha, commitSha,
                prNumber, stage, 1L, EXPIRES, CREATED, EXPIRES, null);
    }

    private static String headBranch() {
        return "devflow/draft-pr/" + OPERATION_ID;
    }

    private static String pullsPath(int page) {
        return "/repos/" + REPO + "/pulls?state=all&head=org%3Adevflow%2Fdraft-pr%2F"
                + OPERATION_ID + "&base=" + BASE_BRANCH + "&per_page=100&page=" + page;
    }

    private static String repositoryJson() {
        return "{\"id\":" + REMOTE_ID + ",\"full_name\":\"" + REPO + "\"}";
    }

    private static String baseRefs(String sha) {
        return "[{\"ref\":\"refs/heads/" + BASE_BRANCH
                + "\",\"object\":{\"type\":\"commit\",\"sha\":\"" + sha + "\"}}]";
    }

    private static String exactHeadRefs(String sha) {
        return "[{\"ref\":\"refs/heads/" + headBranch()
                + "\",\"object\":{\"type\":\"commit\",\"sha\":\"" + sha + "\"}}]";
    }

    private static String baseCommitJson() {
        return "{\"sha\":\"" + BASE_SHA + "\",\"tree\":{\"sha\":\"" + BASE_TREE + "\"}}";
    }

    private static String expectedCommitJson(String commitSha, String treeSha) {
        return "{\"sha\":\"" + commitSha + "\",\"tree\":{\"sha\":\"" + treeSha
                + "\"},\"parents\":[{\"sha\":\"" + BASE_SHA + "\"}]}";
    }

    private static String prJson(long number, String state, boolean draft, String headSha) {
        return "{\"number\":" + number + ",\"state\":\"" + state + "\",\"draft\":" + draft
                + ",\"html_url\":\"https://github.com/" + REPO + "/pull/" + number + "\","
                + "\"base\":{\"ref\":\"" + BASE_BRANCH + "\",\"sha\":\"" + BASE_SHA
                + "\",\"repo\":{\"id\":" + REMOTE_ID + ",\"full_name\":\"" + REPO + "\"}},"
                + "\"head\":{\"ref\":\"" + headBranch() + "\",\"sha\":\"" + headSha
                + "\",\"repo\":{\"id\":" + REMOTE_ID + ",\"full_name\":\"" + REPO + "\"}}}";
    }

    private static final class Script {
        private final ObjectMapper json = new ObjectMapper();
        private final ArrayDeque<Step> steps = new ArrayDeque<>();
        private final List<CallRecord> calls = new ArrayList<>();

        void ok(String path, String response) {
            ok(path, response, false);
        }

        void ok(String path, String response, boolean hasNext) {
            steps.addLast(new Step(path, response, hasNext, null));
        }

        void failure(String path, GitHubAppTransport.ProviderFailure failure) {
            steps.addLast(new Step(path, null, false, failure));
        }

        GitHubAppTransport.Exchange exchange() {
            return (path, token, body, timeout) -> {
                assertThat(token).isEqualTo(TOKEN);
                assertThat(body).isNull();
                assertThat(timeout).isNotNull();
                assertThat(timeout.toMillis()).isPositive();
                Step step = steps.pollFirst();
                assertThat(step).as("Unexpected request to %s", path).isNotNull();
                assertThat(path).isEqualTo(step.path());
                calls.add(new CallRecord(path, body));
                if (step.failure() != null) {
                    throw step.failure();
                }
                return new GitHubAppTransport.Reply(json.readTree(step.response()), step.hasNext());
            };
        }

        int remaining() {
            return steps.size();
        }

        long writes() {
            return calls.stream().filter(call -> call.body() != null).count();
        }

        private record Step(String path, String response, boolean hasNext,
                            GitHubAppTransport.ProviderFailure failure) {
        }

        private record CallRecord(String path, String body) {
        }
    }
}
