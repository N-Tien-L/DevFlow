package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DraftPrPublishClientTest {
    private static final String TOKEN = "scoped-provider-token";
    private static final String REPO = "org/repo";
    private static final String BASE_BRANCH = "main";
    private static final String BASE_SHA = "1".repeat(40);
    private static final String BASE_TREE = "2".repeat(40);
    private static final String NEW_TREE = "3".repeat(40);
    private static final String COMMIT_SHA = "4".repeat(40);
    private static final String PARENT_TREE = "6".repeat(40);
    private static final String FILE_PATH = "src/tool.sh";
    private static final String CONTENT = "echo hi\n";
    private static final String MODE = "100755";
    private static final UUID OPERATION_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final java.time.Instant INSTANT = java.time.Instant.parse("2026-12-20T00:05:00Z");

    @Test
    void createsDraftPullRequestAndVerifiesReturnedFields() throws Exception {
        String blobSha = gitBlobSha(CONTENT.getBytes(StandardCharsets.UTF_8));
        Script script = new Script();
        addVerificationResponses(script, blobSha);
        script.ok("/repos/" + REPO + "/git/ref/heads/devflow/draft-pr/" + OPERATION_ID, null,
                "{\"ref\":\"refs/heads/devflow/draft-pr/" + OPERATION_ID
                        + "\",\"object\":{\"sha\":\"" + COMMIT_SHA + "\",\"type\":\"commit\"}}");
        script.ok("/repos/" + REPO + "/pulls", expectedPullBody(), pullResponseJson());

        DraftPrGitObjects gitObjects = new DraftPrGitObjects(script.exchange());
        DraftPrPublishClient client = new DraftPrPublishClient(gitObjects, script.exchange());

        DraftPrPublishClient.Link link = client.createDraftPullRequest(scope(), TOKEN, operation(),
                new DraftPrGitObjects.Commit(COMMIT_SHA, NEW_TREE), () -> {});

        assertThat(link.number()).isEqualTo(17L);
        assertThat(link.url()).isEqualTo("https://github.com/" + REPO + "/pull/17");
        assertThat(link.toString()).doesNotContain(TOKEN).doesNotContain(link.url());
        assertThat(script.remaining()).isZero();
    }

    @Test
    void rejectsBaseDriftWithoutCreatingPullRequest() throws Exception {
        Script script = new Script();
        script.ok("/repos/" + REPO, null, repositoryJson());
        script.ok("/repos/" + REPO + "/git/ref/heads/" + BASE_BRANCH, null, refJson("9".repeat(40)));

        DraftPrGitObjects gitObjects = new DraftPrGitObjects(script.exchange());
        DraftPrPublishClient client = new DraftPrPublishClient(gitObjects, script.exchange());

        assertThatThrownBy(() -> client.createDraftPullRequest(scope(), TOKEN, operation(),
                new DraftPrGitObjects.Commit(COMMIT_SHA, NEW_TREE), () -> {}))
                .isInstanceOfSatisfying(DraftPrGitObjects.PublishFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo(DraftPrGitObjects.FailureCode.DRIFT));
        assertThat(script.requests("/repos/" + REPO + "/pulls")).isZero();
    }

    @Test
    void marksInvalidPullResponseUncertainWithoutRetry() throws Exception {
        String blobSha = gitBlobSha(CONTENT.getBytes(StandardCharsets.UTF_8));
        Script script = new Script();
        addVerificationResponses(script, blobSha);
        script.ok("/repos/" + REPO + "/git/ref/heads/devflow/draft-pr/" + OPERATION_ID, null,
                "{\"ref\":\"refs/heads/devflow/draft-pr/" + OPERATION_ID
                        + "\",\"object\":{\"sha\":\"" + COMMIT_SHA + "\",\"type\":\"commit\"}}");
        script.ok("/repos/" + REPO + "/pulls", expectedPullBody(),
                pullResponseJson().replace("\"draft\":true", "\"draft\":false"));

        DraftPrGitObjects gitObjects = new DraftPrGitObjects(script.exchange());
        DraftPrPublishClient client = new DraftPrPublishClient(gitObjects, script.exchange());

        assertThatThrownBy(() -> client.createDraftPullRequest(scope(), TOKEN, operation(),
                new DraftPrGitObjects.Commit(COMMIT_SHA, NEW_TREE), () -> {}))
                .isInstanceOfSatisfying(DraftPrGitObjects.PublishFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo(DraftPrGitObjects.FailureCode.UNCERTAIN);
                    assertThat(failure.toString()).doesNotContain(TOKEN).doesNotContain(CONTENT);
                });
        assertThat(script.requests("/repos/" + REPO + "/pulls")).isEqualTo(1);
    }

    @Test
    void marksTimedOutPullCreationUncertainWithoutRetry() throws Exception {
        String blobSha = gitBlobSha(CONTENT.getBytes(StandardCharsets.UTF_8));
        Script script = new Script();
        addVerificationResponses(script, blobSha);
        script.ok("/repos/" + REPO + "/git/ref/heads/devflow/draft-pr/" + OPERATION_ID, null,
                "{\"ref\":\"refs/heads/devflow/draft-pr/" + OPERATION_ID
                        + "\",\"object\":{\"sha\":\"" + COMMIT_SHA + "\",\"type\":\"commit\"}}");
        script.failure("/repos/" + REPO + "/pulls", expectedPullBody(),
                new GitHubAppTransport.ProviderFailure(GitHubAppTransport.Failure.TRANSIENT));

        DraftPrGitObjects gitObjects = new DraftPrGitObjects(script.exchange());
        DraftPrPublishClient client = new DraftPrPublishClient(gitObjects, script.exchange());

        assertThatThrownBy(() -> client.createDraftPullRequest(scope(), TOKEN, operation(),
                new DraftPrGitObjects.Commit(COMMIT_SHA, NEW_TREE), () -> {}))
                .isInstanceOfSatisfying(DraftPrGitObjects.PublishFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo(DraftPrGitObjects.FailureCode.UNCERTAIN));
        assertThat(script.requests("/repos/" + REPO + "/pulls")).isEqualTo(1);
    }

    private static void addVerificationResponses(Script script, String blobSha) {
        script.ok("/repos/" + REPO, null, repositoryJson());
        script.ok("/repos/" + REPO + "/git/ref/heads/" + BASE_BRANCH, null, refJson(BASE_SHA));
        script.ok("/repos/" + REPO + "/git/commits/" + BASE_SHA, null, commitJson(BASE_SHA, BASE_TREE));
        script.ok("/repos/" + REPO + "/git/trees/" + BASE_TREE + "?recursive=1", null,
                treeJson(BASE_TREE, MODE, "5".repeat(40)));
        script.ok("/repos/" + REPO + "/git/trees/" + NEW_TREE + "?recursive=1", null,
                treeJson(NEW_TREE, MODE, blobSha));
        script.ok("/repos/" + REPO + "/git/commits/" + COMMIT_SHA, null,
                commitReplyJson(COMMIT_SHA, NEW_TREE));
    }

    private static DraftPrAdmission.Scope scope() {
        return new DraftPrAdmission.Scope(
                UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"),
                UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"),
                UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc"),
                UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd"),
                UUID.fromString("eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee"),
                "789", 2, "f".repeat(40),
                UUID.fromString("99999999-9999-9999-9999-999999999999"),
                456L, 123L, REPO, 1L, 1L,
                UUID.fromString("77777777-7777-7777-7777-777777777777"),
                java.time.Instant.parse("2026-12-20T00:10:00Z"));
    }

    private static DraftPrGitObjects.Operation operation() {
        return new DraftPrGitObjects.Operation(OPERATION_ID, INSTANT, BASE_BRANCH, BASE_SHA, BASE_TREE,
                Map.of(FILE_PATH, CONTENT.getBytes(StandardCharsets.UTF_8)));
    }

    private static String expectedPullBody() {
        return "{\"title\":\"DevFlow draft " + OPERATION_ID + "\",\"body\":\"Draft changes proposed by "
                + "DevFlow for operation " + OPERATION_ID + ".\",\"head\":\"devflow/draft-pr/"
                + OPERATION_ID + "\",\"base\":\"" + BASE_BRANCH + "\",\"draft\":true}";
    }

    private static String pullResponseJson() {
        return "{\"number\":17,\"state\":\"open\",\"draft\":true,"
                + "\"html_url\":\"https://github.com/" + REPO + "/pull/17\","
                + "\"base\":{\"ref\":\"" + BASE_BRANCH + "\",\"sha\":\"" + BASE_SHA
                + "\",\"repo\":{\"id\":456,\"full_name\":\"" + REPO + "\"}},"
                + "\"head\":{\"ref\":\"devflow/draft-pr/" + OPERATION_ID + "\",\"sha\":\"" + COMMIT_SHA
                + "\",\"repo\":{\"id\":456,\"full_name\":\"" + REPO + "\"}}}";
    }

    private static String repositoryJson() {
        return "{\"id\":456,\"full_name\":\"" + REPO
                + "\",\"default_branch\":\"" + BASE_BRANCH + "\"}";
    }

    private static String refJson(String sha) {
        return "{\"ref\":\"refs/heads/" + BASE_BRANCH + "\",\"object\":{\"sha\":\"" + sha
                + "\",\"type\":\"commit\"}}";
    }

    private static String commitJson(String sha, String treeSha) {
        return "{\"sha\":\"" + sha + "\",\"tree\":{\"sha\":\"" + treeSha + "\"}}";
    }

    private static String commitReplyJson(String sha, String treeSha) {
        return "{\"sha\":\"" + sha + "\",\"tree\":{\"sha\":\"" + treeSha
                + "\"},\"parents\":[{\"sha\":\"" + BASE_SHA + "\"}]}";
    }

    private static String treeJson(String treeSha, String mode, String blobSha) {
        return "{\"sha\":\"" + treeSha + "\",\"truncated\":false,\"tree\":["
                + "{\"path\":\"src\",\"mode\":\"040000\",\"type\":\"tree\",\"sha\":\"" + PARENT_TREE + "\"},"
                + "{\"path\":\"" + FILE_PATH + "\",\"mode\":\"" + mode + "\",\"type\":\"blob\",\"sha\":\""
                + blobSha + "\"}]}";
    }

    private static String gitBlobSha(byte[] content) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-1");
        digest.update(("blob " + content.length + "\0").getBytes(StandardCharsets.US_ASCII));
        digest.update(content);
        return HexFormat.of().formatHex(digest.digest());
    }

    private static final class Script {
        private final ObjectMapper json = new ObjectMapper();
        private final ArrayDeque<Step> steps = new ArrayDeque<>();
        private final List<String> requests = new ArrayList<>();

        void ok(String path, String body, String response) {
            steps.addLast(new Step(path, body, response, null));
        }

        void failure(String path, String body, GitHubAppTransport.ProviderFailure failure) {
            steps.addLast(new Step(path, body, null, failure));
        }

        GitHubAppTransport.Exchange exchange() {
            return (path, token, body, timeout) -> {
                assertThat(token).isEqualTo(TOKEN);
                assertThat(timeout).isNotNull();
                assertThat(timeout.toMillis()).isGreaterThan(0L);
                Step step = steps.pollFirst();
                assertThat(step).as("Unexpected request to %s", path).isNotNull();
                assertThat(path).isEqualTo(step.path());
                assertThat(body).isEqualTo(step.body());
                requests.add(path);
                if (step.failure() != null) {
                    throw step.failure();
                }
                return new GitHubAppTransport.Reply(json.readTree(step.response()), false);
            };
        }

        int remaining() {
            return steps.size();
        }

        long requests(String path) {
            return requests.stream().filter(path::equals).count();
        }

        private record Step(String path, String body, String response,
                            GitHubAppTransport.ProviderFailure failure) {}
    }
}
