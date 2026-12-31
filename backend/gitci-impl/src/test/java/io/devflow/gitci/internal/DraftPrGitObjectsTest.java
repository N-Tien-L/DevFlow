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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DraftPrGitObjectsTest {
    private static final String TOKEN = "scoped-provider-token";
    private static final String REPO = "org/repo";
    private static final String BASE_BRANCH = "main";
    private static final String BASE_SHA = "1".repeat(40);
    private static final String BASE_TREE = "2".repeat(40);
    private static final String NEW_TREE = "3".repeat(40);
    private static final String COMMIT_SHA = "4".repeat(40);
    private static final String BASE_BLOB = "5".repeat(40);
    private static final String PARENT_TREE = "6".repeat(40);
    private static final String FILE_PATH = "src/tool.sh";
    private static final String CONTENT = "echo hi\n";
    private static final String MODE = "100755";
    private static final String UNRELATED_ENTRIES = ",{\"path\":\"link\",\"mode\":\"120000\",\"type\":\"blob\",\"sha\":\""
            + "7".repeat(40) + "\"},{\"path\":\"vendor\",\"mode\":\"160000\",\"type\":\"commit\",\"sha\":\""
            + "8".repeat(40) + "\"}";
    private static final UUID OPERATION_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final java.time.Instant INSTANT = java.time.Instant.parse("2026-12-20T00:05:00Z");

    @Test
    void createsTreeFromVerifiedBaseAndPreservesExecutableMode() throws Exception {
        Script script = new Script();
        script.ok("/repos/" + REPO, null, repositoryJson());
        script.ok("/repos/" + REPO + "/git/ref/heads/" + BASE_BRANCH, null, refJson(BASE_SHA));
        script.ok("/repos/" + REPO + "/git/commits/" + BASE_SHA, null, commitJson(BASE_SHA, BASE_TREE));
        script.ok("/repos/" + REPO + "/git/trees/" + BASE_TREE + "?recursive=1", null,
                treeJson(BASE_TREE, MODE, BASE_BLOB));
        script.ok("/repos/" + REPO + "/git/trees", expectedTreeBody(), "{\"sha\":\"" + NEW_TREE + "\"}");

        DraftPrGitObjects client = new DraftPrGitObjects(script.exchange());
        DraftPrGitObjects.Operation operation = operation();

        DraftPrGitObjects.Tree tree = client.createTree(scope(), TOKEN, operation, () -> {});

        assertThat(tree.sha()).isEqualTo(NEW_TREE);
        assertThat(script.remaining()).isZero();
        assertThat(operation.toString()).doesNotContain(TOKEN).doesNotContain(FILE_PATH).doesNotContain(CONTENT);
    }

    @Test
    void rejectsBaseDriftBeforeAnyMutation() throws Exception {
        Script script = new Script();
        script.ok("/repos/" + REPO, null, repositoryJson());
        script.ok("/repos/" + REPO + "/git/ref/heads/" + BASE_BRANCH, null, refJson("9".repeat(40)));

        DraftPrGitObjects client = new DraftPrGitObjects(script.exchange());

        assertThatThrownBy(() -> client.createTree(scope(), TOKEN, operation(), () -> {}))
                .isInstanceOfSatisfying(DraftPrGitObjects.PublishFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo(DraftPrGitObjects.FailureCode.DRIFT));
        assertThat(script.requests("/repos/" + REPO + "/git/trees")).isZero();
    }

    @Test
    void rejectsChangedDefaultBranchEvenWhenPinnedBaseRefIsUnchanged() throws Exception {
        Script script = new Script();
        script.ok("/repos/" + REPO, null, repositoryJson("trunk"));
        script.ok("/repos/" + REPO + "/git/ref/heads/" + BASE_BRANCH, null, refJson(BASE_SHA));

        DraftPrGitObjects client = new DraftPrGitObjects(script.exchange());

        assertThatThrownBy(() -> client.createTree(scope(), TOKEN, operation(), () -> {}))
                .isInstanceOfSatisfying(DraftPrGitObjects.PublishFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo(DraftPrGitObjects.FailureCode.DRIFT));
        assertThat(script.requests("/repos/" + REPO + "/git/trees")).isZero();
    }

    @Test
    void rejectsSymlinkAndDoesNotWrite() throws Exception {
        Script script = new Script();
        script.ok("/repos/" + REPO, null, repositoryJson());
        script.ok("/repos/" + REPO + "/git/ref/heads/" + BASE_BRANCH, null, refJson(BASE_SHA));
        script.ok("/repos/" + REPO + "/git/commits/" + BASE_SHA, null, commitJson(BASE_SHA, BASE_TREE));
        script.ok("/repos/" + REPO + "/git/trees/" + BASE_TREE + "?recursive=1", null,
                treeJson(BASE_TREE, "120000", BASE_BLOB));

        DraftPrGitObjects client = new DraftPrGitObjects(script.exchange());

        assertThatThrownBy(() -> client.createTree(scope(), TOKEN, operation(), () -> {}))
                .isInstanceOfSatisfying(DraftPrGitObjects.PublishFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo(DraftPrGitObjects.FailureCode.UNSAFE);
                    assertThat(failure.toString()).doesNotContain(TOKEN).doesNotContain(FILE_PATH).doesNotContain(CONTENT);
                });
        assertThat(script.requests("/repos/" + REPO + "/git/trees")).isZero();
    }

    @ParameterizedTest
    @CsvSource({"120000, blob", "160000, commit"})
    void rejectsPathsBeneathSymlinksAndGitlinks(String mode, String type) {
        Script script = new Script();
        script.ok("/repos/" + REPO, null, repositoryJson());
        script.ok("/repos/" + REPO + "/git/ref/heads/" + BASE_BRANCH, null, refJson(BASE_SHA));
        script.ok("/repos/" + REPO + "/git/commits/" + BASE_SHA, null, commitJson(BASE_SHA, BASE_TREE));
        script.ok("/repos/" + REPO + "/git/trees/" + BASE_TREE + "?recursive=1", null,
                treeJson(BASE_TREE, MODE, BASE_BLOB)
                        .replace("\"040000\",\"type\":\"tree\"", "\"" + mode + "\",\"type\":\"" + type + "\""));

        assertThatThrownBy(() -> new DraftPrGitObjects(script.exchange()).createTree(scope(), TOKEN, operation(), () -> {}))
                .isInstanceOfSatisfying(DraftPrGitObjects.PublishFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo(DraftPrGitObjects.FailureCode.UNSAFE));
        assertThat(script.requests("/repos/" + REPO + "/git/trees")).isZero();
    }

    @Test
    void createsCommitWithExactTreeSingleParentAndDeterministicMetadata() throws Exception {
        String blobSha = gitBlobSha(CONTENT.getBytes(StandardCharsets.UTF_8));
        Script script = new Script();
        script.ok("/repos/" + REPO, null, repositoryJson());
        script.ok("/repos/" + REPO + "/git/ref/heads/" + BASE_BRANCH, null, refJson(BASE_SHA));
        script.ok("/repos/" + REPO + "/git/commits/" + BASE_SHA, null, commitJson(BASE_SHA, BASE_TREE));
        script.ok("/repos/" + REPO + "/git/trees/" + BASE_TREE + "?recursive=1", null,
                treeJson(BASE_TREE, MODE, BASE_BLOB));
        script.ok("/repos/" + REPO + "/git/trees/" + NEW_TREE + "?recursive=1", null,
                treeJson(NEW_TREE, MODE, blobSha));
        script.ok("/repos/" + REPO + "/git/commits", expectedCommitBody(), commitReplyJson(COMMIT_SHA, NEW_TREE));

        DraftPrGitObjects client = new DraftPrGitObjects(script.exchange());

        DraftPrGitObjects.Commit commit = client.createCommit(scope(), TOKEN, operation(),
                new DraftPrGitObjects.Tree(NEW_TREE), () -> {});

        assertThat(commit.sha()).isEqualTo(COMMIT_SHA);
        assertThat(commit.treeSha()).isEqualTo(NEW_TREE);
        assertThat(script.remaining()).isZero();
    }

    @Test
    void preservesUnrelatedSymlinksAndGitlinksAcrossCommitCreation() throws Exception {
        Script script = commitPreflight(
                appendEntries(treeJson(BASE_TREE, MODE, BASE_BLOB), UNRELATED_ENTRIES),
                appendEntries(treeJson(NEW_TREE, MODE, gitBlobSha(CONTENT.getBytes(StandardCharsets.UTF_8))),
                        UNRELATED_ENTRIES));
        script.ok("/repos/" + REPO + "/git/commits", expectedCommitBody(), commitReplyJson(COMMIT_SHA, NEW_TREE));

        assertThat(new DraftPrGitObjects(script.exchange()).createCommit(
                scope(), TOKEN, operation(), new DraftPrGitObjects.Tree(NEW_TREE), () -> {}).sha()).isEqualTo(COMMIT_SHA);
        assertThat(script.remaining()).isZero();
    }

    @Test
    void refusesCommitWhenResultTreeAlsoChangesAnUntouchedBlob() throws Exception {
        String unrelated = ",{\"path\":\"README.md\",\"mode\":\"100644\",\"type\":\"blob\",\"sha\":\"%s\"}";
        Script script = commitPreflight(
                appendEntries(treeJson(BASE_TREE, MODE, BASE_BLOB), unrelated.formatted("7".repeat(40))),
                appendEntries(treeJson(NEW_TREE, MODE, gitBlobSha(CONTENT.getBytes(StandardCharsets.UTF_8))),
                        unrelated.formatted("8".repeat(40))));
        script.ok("/repos/" + REPO + "/git/commits", expectedCommitBody(), commitReplyJson(COMMIT_SHA, NEW_TREE));

        assertThatThrownBy(() -> new DraftPrGitObjects(script.exchange()).createCommit(
                scope(), TOKEN, operation(), new DraftPrGitObjects.Tree(NEW_TREE), () -> {}))
                .isInstanceOfSatisfying(DraftPrGitObjects.PublishFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo(DraftPrGitObjects.FailureCode.CONFLICT));
        assertThat(script.requests("/repos/" + REPO + "/git/commits")).isZero();
    }

    @Test
    void refusesCommitWhenTouchedBlobDoesNotMatchTheReviewedBytes() throws Exception {
        Script script = commitPreflight(treeJson(BASE_TREE, MODE, BASE_BLOB), treeJson(NEW_TREE, MODE, BASE_BLOB));

        assertThatThrownBy(() -> new DraftPrGitObjects(script.exchange()).createCommit(
                scope(), TOKEN, operation(), new DraftPrGitObjects.Tree(NEW_TREE), () -> {}))
                .isInstanceOfSatisfying(DraftPrGitObjects.PublishFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo(DraftPrGitObjects.FailureCode.CONFLICT));
        assertThat(script.requests("/repos/" + REPO + "/git/commits")).isZero();
    }

    @Test
    void refusesRefWhenNewCommitHasAnUnexpectedParent() throws Exception {
        String blobSha = gitBlobSha(CONTENT.getBytes(StandardCharsets.UTF_8));
        Script script = commitPreflight(treeJson(BASE_TREE, MODE, BASE_BLOB), treeJson(NEW_TREE, MODE, blobSha));
        script.ok("/repos/" + REPO + "/git/commits/" + COMMIT_SHA, null,
                commitReplyJson(COMMIT_SHA, NEW_TREE).replace(BASE_SHA, "9".repeat(40)));

        assertThatThrownBy(() -> new DraftPrGitObjects(script.exchange()).createRef(
                scope(), TOKEN, operation(), new DraftPrGitObjects.Tree(NEW_TREE),
                new DraftPrGitObjects.Commit(COMMIT_SHA, NEW_TREE), () -> {}))
                .isInstanceOfSatisfying(DraftPrGitObjects.PublishFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo(DraftPrGitObjects.FailureCode.DRIFT));
        assertThat(script.requests("/repos/" + REPO + "/git/refs")).isZero();
    }

    private static Script commitPreflight(String baseTree, String createdTree) {
        Script script = new Script();
        script.ok("/repos/" + REPO, null, repositoryJson());
        script.ok("/repos/" + REPO + "/git/ref/heads/" + BASE_BRANCH, null, refJson(BASE_SHA));
        script.ok("/repos/" + REPO + "/git/commits/" + BASE_SHA, null, commitJson(BASE_SHA, BASE_TREE));
        script.ok("/repos/" + REPO + "/git/trees/" + BASE_TREE + "?recursive=1", null, baseTree);
        script.ok("/repos/" + REPO + "/git/trees/" + NEW_TREE + "?recursive=1", null, createdTree);
        return script;
    }

    private static String appendEntries(String tree, String entries) {
        return tree.substring(0, tree.length() - 2) + entries + "]}";
    }

    @Test
    void createsOnlyANewRefWhenNoConflictingRefExists() throws Exception {
        String blobSha = gitBlobSha(CONTENT.getBytes(StandardCharsets.UTF_8));
        String headRef = "refs/heads/devflow/draft-pr/" + OPERATION_ID;
        Script script = new Script();
        script.ok("/repos/" + REPO, null, repositoryJson());
        script.ok("/repos/" + REPO + "/git/ref/heads/" + BASE_BRANCH, null, refJson(BASE_SHA));
        script.ok("/repos/" + REPO + "/git/commits/" + BASE_SHA, null, commitJson(BASE_SHA, BASE_TREE));
        script.ok("/repos/" + REPO + "/git/trees/" + BASE_TREE + "?recursive=1", null,
                treeJson(BASE_TREE, MODE, BASE_BLOB));
        script.ok("/repos/" + REPO + "/git/trees/" + NEW_TREE + "?recursive=1", null,
                treeJson(NEW_TREE, MODE, blobSha));
        script.ok("/repos/" + REPO + "/git/commits/" + COMMIT_SHA, null, commitReplyJson(COMMIT_SHA, NEW_TREE));
        script.ok("/repos/" + REPO + "/git/matching-refs/heads/devflow/draft-pr/" + OPERATION_ID, null, "[]");
        script.ok("/repos/" + REPO + "/git/refs", expectedRefBody(),
                "{\"ref\":\"" + headRef + "\",\"object\":{\"sha\":\"" + COMMIT_SHA + "\",\"type\":\"commit\"}}");

        DraftPrGitObjects client = new DraftPrGitObjects(script.exchange());

        DraftPrGitObjects.Head head = client.createRef(scope(), TOKEN, operation(),
                new DraftPrGitObjects.Tree(NEW_TREE),
                new DraftPrGitObjects.Commit(COMMIT_SHA, NEW_TREE), () -> {});

        assertThat(head.ref()).isEqualTo(headRef);
        assertThat(head.sha()).isEqualTo(COMMIT_SHA);
        assertThat(script.remaining()).isZero();
    }

    @Test
    void rejectsConflictingRefWithoutCreatingOne() throws Exception {
        String blobSha = gitBlobSha(CONTENT.getBytes(StandardCharsets.UTF_8));
        Script script = new Script();
        script.ok("/repos/" + REPO, null, repositoryJson());
        script.ok("/repos/" + REPO + "/git/ref/heads/" + BASE_BRANCH, null, refJson(BASE_SHA));
        script.ok("/repos/" + REPO + "/git/commits/" + BASE_SHA, null, commitJson(BASE_SHA, BASE_TREE));
        script.ok("/repos/" + REPO + "/git/trees/" + BASE_TREE + "?recursive=1", null,
                treeJson(BASE_TREE, MODE, BASE_BLOB));
        script.ok("/repos/" + REPO + "/git/trees/" + NEW_TREE + "?recursive=1", null,
                treeJson(NEW_TREE, MODE, blobSha));
        script.ok("/repos/" + REPO + "/git/commits/" + COMMIT_SHA, null, commitReplyJson(COMMIT_SHA, NEW_TREE));
        script.ok("/repos/" + REPO + "/git/matching-refs/heads/devflow/draft-pr/" + OPERATION_ID, null,
                "[{\"ref\":\"refs/heads/devflow/draft-pr/" + OPERATION_ID
                        + "-extra\",\"object\":{\"sha\":\"" + COMMIT_SHA + "\",\"type\":\"commit\"}}]");

        DraftPrGitObjects client = new DraftPrGitObjects(script.exchange());

        assertThatThrownBy(() -> client.createRef(scope(), TOKEN, operation(),
                new DraftPrGitObjects.Tree(NEW_TREE),
                new DraftPrGitObjects.Commit(COMMIT_SHA, NEW_TREE), () -> {}))
                .isInstanceOfSatisfying(DraftPrGitObjects.PublishFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo(DraftPrGitObjects.FailureCode.CONFLICT));
        assertThat(script.requests("/repos/" + REPO + "/git/refs")).isZero();
    }

    @Test
    void marksTimedOutMutationUncertainWithoutRetry() throws Exception {
        Script script = new Script();
        script.ok("/repos/" + REPO, null, repositoryJson());
        script.ok("/repos/" + REPO + "/git/ref/heads/" + BASE_BRANCH, null, refJson(BASE_SHA));
        script.ok("/repos/" + REPO + "/git/commits/" + BASE_SHA, null, commitJson(BASE_SHA, BASE_TREE));
        script.ok("/repos/" + REPO + "/git/trees/" + BASE_TREE + "?recursive=1", null,
                treeJson(BASE_TREE, MODE, BASE_BLOB));
        script.failure("/repos/" + REPO + "/git/trees", expectedTreeBody(),
                new GitHubAppTransport.ProviderFailure(GitHubAppTransport.Failure.TRANSIENT));

        DraftPrGitObjects client = new DraftPrGitObjects(script.exchange());

        assertThatThrownBy(() -> client.createTree(scope(), TOKEN, operation(), () -> {}))
                .isInstanceOfSatisfying(DraftPrGitObjects.PublishFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo(DraftPrGitObjects.FailureCode.UNCERTAIN);
                    assertThat(failure.toString()).doesNotContain(TOKEN).doesNotContain(CONTENT);
                });
        assertThat(script.requests("/repos/" + REPO + "/git/trees")).isEqualTo(1);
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

    private static String expectedTreeBody() {
        return "{\"base_tree\":\"" + BASE_TREE + "\",\"tree\":[{\"path\":\"" + FILE_PATH
                + "\",\"mode\":\"" + MODE + "\",\"type\":\"blob\",\"content\":\"echo hi\\n\"}]}";
    }

    private static String expectedCommitBody() {
        return "{\"message\":\"DevFlow draft " + OPERATION_ID + "\",\"tree\":\"" + NEW_TREE
                + "\",\"parents\":[\"" + BASE_SHA + "\"],\"author\":{\"name\":\"DevFlow\","
                + "\"email\":\"devflow@example.invalid\",\"date\":\"" + INSTANT + "\"},"
                + "\"committer\":{\"name\":\"DevFlow\",\"email\":\"devflow@example.invalid\","
                + "\"date\":\"" + INSTANT + "\"}}";
    }

    private static String expectedRefBody() {
        return "{\"ref\":\"refs/heads/devflow/draft-pr/" + OPERATION_ID + "\",\"sha\":\"" + COMMIT_SHA + "\"}";
    }

    private static String repositoryJson() {
        return repositoryJson(BASE_BRANCH);
    }

    private static String repositoryJson(String defaultBranch) {
        return "{\"id\":456,\"full_name\":\"" + REPO + "\",\"default_branch\":\""
                + defaultBranch + "\"}";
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
