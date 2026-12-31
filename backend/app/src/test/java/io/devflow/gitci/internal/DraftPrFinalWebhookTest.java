package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;

class DraftPrFinalWebhookTest {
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
    private static final UUID OPERATION_ID =
            UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final java.time.Instant INSTANT =
            java.time.Instant.parse("2026-12-20T00:05:00Z");

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void generatedDraftMetadataReplaysWithoutTaskReferencesOrTransitions() throws Exception {
        JsonNode commitBody = generatedCommitBody();
        JsonNode pullBody = generatedPullRequestBody();

        String commitMessage = commitBody.get("message").textValue();
        String pullTitle = pullBody.get("title").textValue();
        String pullBodyText = pullBody.get("body").textValue();
        String headBranch = pullBody.get("head").textValue();

        assertThat(commitMessage).isEqualTo("DevFlow draft " + OPERATION_ID);
        assertThat(commitMessage).doesNotContain("T-");
        assertThat(pullTitle).isEqualTo("DevFlow draft " + OPERATION_ID);
        assertThat(pullBodyText).isEqualTo("Draft changes proposed by DevFlow for operation "
                + OPERATION_ID + ".");
        assertThat(headBranch).isEqualTo("devflow/draft-pr/" + OPERATION_ID);
        assertThat(pullBody.path("draft").booleanValue()).isTrue();
        assertThat(pullBody.path("base").textValue()).isEqualTo(BASE_BRANCH);

        TaskReferenceParser parser = new TaskReferenceParser();
        assertThat(parser.parse(commitMessage)).isEmpty();
        assertThat(parser.parse(pullTitle)).isEmpty();
        assertThat(parser.parse(pullBodyText)).isEmpty();
        assertThat(parser.parse(headBranch)).isEmpty();

        GitWebhookIngestion ingestion = ingestion();
        JsonNode pushFixture = pushFixture(commitMessage, headBranch);
        JsonNode pullFixture = pullFixture(pullTitle, pullBodyText, headBranch);

        GitWebhookIngestion.Plan pushPlan = ingestion.prepare("push", pushFixture, "456");
        GitWebhookIngestion.Plan pullPlan = ingestion.prepare(
                "pull_request", pullFixture, "456");

        assertThat(pushPlan.ignoredReason()).isNull();
        assertThat(pushPlan.commits()).hasSize(1);
        assertThat(pushPlan.commits().get(0).message()).isEqualTo(commitMessage);
        assertThat(pushPlan.commits().get(0).references().keys()).isEmpty();

        assertThat(pullPlan.ignoredReason()).isNull();
        assertThat(pullPlan.pr()).isNotNull();
        assertThat(pullPlan.pr().title()).isEqualTo(pullTitle);
        assertThat(pullPlan.pr().head()).isEqualTo(headBranch);
        assertThat(pullPlan.pr().headSha()).isEqualTo(COMMIT_SHA);
        assertThat(pullPlan.pr().references().keys()).isEmpty();
    }

    private JsonNode generatedCommitBody() throws Exception {
        String blobSha = gitBlobSha(CONTENT.getBytes(StandardCharsets.UTF_8));
        Script script = new Script();
        script.ok("/repos/" + REPO, null, repositoryJson());
        script.ok("/repos/" + REPO + "/git/ref/heads/" + BASE_BRANCH, null, refJson(BASE_SHA));
        script.ok("/repos/" + REPO + "/git/commits/" + BASE_SHA, null,
                commitJson(BASE_SHA, BASE_TREE));
        script.ok("/repos/" + REPO + "/git/trees/" + BASE_TREE + "?recursive=1", null,
                treeJson(BASE_TREE, MODE, BASE_BLOB));
        script.ok("/repos/" + REPO + "/git/trees/" + NEW_TREE + "?recursive=1", null,
                treeJson(NEW_TREE, MODE, blobSha));
        script.okAnyBody("/repos/" + REPO + "/git/commits",
                commitReplyJson(COMMIT_SHA, NEW_TREE));

        DraftPrGitObjects gitObjects = new DraftPrGitObjects(script.exchange());
        DraftPrGitObjects.Commit commit = gitObjects.createCommit(
                scope(), TOKEN, operation(), new DraftPrGitObjects.Tree(NEW_TREE), () -> {});

        assertThat(commit.sha()).isEqualTo(COMMIT_SHA);
        assertThat(commit.treeSha()).isEqualTo(NEW_TREE);
        assertThat(script.remaining()).isZero();
        return json.readTree(script.body("/repos/" + REPO + "/git/commits"));
    }

    private JsonNode generatedPullRequestBody() throws Exception {
        String blobSha = gitBlobSha(CONTENT.getBytes(StandardCharsets.UTF_8));
        Script script = new Script();
        addPrVerificationResponses(script, blobSha);
        script.ok("/repos/" + REPO + "/git/ref/heads/devflow/draft-pr/" + OPERATION_ID, null,
                "{\"ref\":\"refs/heads/devflow/draft-pr/" + OPERATION_ID
                        + "\",\"object\":{\"sha\":\"" + COMMIT_SHA + "\",\"type\":\"commit\"}}");
        script.okAnyBody("/repos/" + REPO + "/pulls", pullResponseJson());

        DraftPrGitObjects gitObjects = new DraftPrGitObjects(script.exchange());
        DraftPrPublishClient client = new DraftPrPublishClient(gitObjects, script.exchange());
        DraftPrPublishClient.Link link = client.createDraftPullRequest(
                scope(), TOKEN, operation(),
                new DraftPrGitObjects.Commit(COMMIT_SHA, NEW_TREE), () -> {});

        assertThat(link.number()).isEqualTo(17L);
        assertThat(link.url()).isEqualTo("https://github.com/" + REPO + "/pull/17");
        assertThat(script.remaining()).isZero();
        return json.readTree(script.body("/repos/" + REPO + "/pulls"));
    }

    private GitWebhookIngestion ingestion() {
        TaskReferenceParser parser = new TaskReferenceParser();
        return new GitWebhookIngestion(
                mock(JdbcTemplate.class),
                mock(ApplicationEventPublisher.class),
                new GitReferenceSourcePolicy(parser),
                new SimpleMeterRegistry(),
                mock(GitDomainEventOutbox.class),
                mock(WorkspaceWriteFence.class));
    }

    private JsonNode pushFixture(String commitMessage, String branch) {
        ObjectNode root = json.createObjectNode();
        root.put("ref", "refs/heads/" + branch);
        root.put("after", COMMIT_SHA);
        root.put("deleted", false);
        ArrayNode commits = root.putArray("commits");
        ObjectNode commit = commits.addObject();
        commit.put("id", COMMIT_SHA);
        commit.put("message", commitMessage);
        commit.put("timestamp", "2026-12-20T00:05:00Z");
        commit.putObject("author").put("username", "devflow-bot");
        return root;
    }

    private JsonNode pullFixture(String title, String body, String branch) {
        ObjectNode root = json.createObjectNode();
        root.put("action", "opened");
        root.put("number", 17);
        ObjectNode pull = root.putObject("pull_request");
        pull.put("number", 17);
        pull.put("title", title);
        pull.put("body", body);
        pull.put("state", "open");
        pull.put("merged", false);
        pull.put("updated_at", "2026-12-20T00:05:00Z");
        pull.put("created_at", "2026-12-20T00:05:00Z");
        ObjectNode head = pull.putObject("head");
        head.put("ref", branch);
        head.put("sha", COMMIT_SHA);
        ObjectNode base = pull.putObject("base");
        base.put("ref", BASE_BRANCH);
        base.putObject("repo").put("id", 456);
        return root;
    }

    private static void addPrVerificationResponses(Script script, String blobSha) {
        script.ok("/repos/" + REPO, null, repositoryJson());
        script.ok("/repos/" + REPO + "/git/ref/heads/" + BASE_BRANCH, null, refJson(BASE_SHA));
        script.ok("/repos/" + REPO + "/git/commits/" + BASE_SHA, null,
                commitJson(BASE_SHA, BASE_TREE));
        script.ok("/repos/" + REPO + "/git/trees/" + BASE_TREE + "?recursive=1", null,
                treeJson(BASE_TREE, MODE, BASE_BLOB));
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
        return new DraftPrGitObjects.Operation(OPERATION_ID, INSTANT, BASE_BRANCH,
                BASE_SHA, BASE_TREE,
                Map.of(FILE_PATH, CONTENT.getBytes(StandardCharsets.UTF_8)));
    }

    private static String repositoryJson() {
        return "{\"id\":456,\"default_branch\":\"" + BASE_BRANCH + "\",\"full_name\":\"" + REPO + "\"}";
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
                + "{\"path\":\"src\",\"mode\":\"040000\",\"type\":\"tree\",\"sha\":\""
                + PARENT_TREE + "\"},"
                + "{\"path\":\"" + FILE_PATH + "\",\"mode\":\"" + mode
                + "\",\"type\":\"blob\",\"sha\":\"" + blobSha + "\"}]}";
    }

    private static String pullResponseJson() {
        return "{\"number\":17,\"state\":\"open\",\"draft\":true,"
                + "\"html_url\":\"https://github.com/" + REPO + "/pull/17\","
                + "\"base\":{\"ref\":\"" + BASE_BRANCH + "\",\"sha\":\"" + BASE_SHA
                + "\",\"repo\":{\"id\":456,\"full_name\":\"" + REPO + "\"}},"
                + "\"head\":{\"ref\":\"devflow/draft-pr/" + OPERATION_ID + "\",\"sha\":\""
                + COMMIT_SHA + "\",\"repo\":{\"id\":456,\"full_name\":\"" + REPO + "\"}}}";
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
        private final List<Request> requests = new ArrayList<>();

        void ok(String path, String body, String response) {
            steps.addLast(new Step(path, body, response, null, true));
        }

        void okAnyBody(String path, String response) {
            steps.addLast(new Step(path, null, response, null, false));
        }

        GitHubAppTransport.Exchange exchange() {
            return (path, token, body, timeout) -> {
                assertThat(token).isEqualTo(TOKEN);
                assertThat(timeout).isNotNull();
                assertThat(timeout.toMillis()).isGreaterThan(0L);
                Step step = steps.pollFirst();
                assertThat(step).as("Unexpected request to %s", path).isNotNull();
                assertThat(path).isEqualTo(step.path());
                if (step.checkBody()) {
                    assertThat(body).isEqualTo(step.body());
                }
                requests.add(new Request(path, body));
                return new GitHubAppTransport.Reply(json.readTree(step.response()), false);
            };
        }

        String body(String path) {
            return requests.stream()
                    .filter(request -> request.path().equals(path))
                    .reduce((first, second) -> second)
                    .map(Request::body)
                    .orElseThrow();
        }

        int remaining() {
            return steps.size();
        }

        private record Step(String path, String body, String response,
                            GitHubAppTransport.ProviderFailure failure, boolean checkBody) {
        }

        private record Request(String path, String body) {
        }
    }
}
