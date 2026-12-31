package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DraftPrBaseClientTest {
    private static final String TOKEN = "scoped-provider-token";
    private static final String BRANCH_SHA = "b".repeat(40);
    private static final String TREE_SHA = "c".repeat(40);
    private static final String BLOB_SHA = "3b18e512dba79e4c8300dd08aeb37f8e728b8dad";
    private static final String BASE_BRANCH = "main";

    private final ObjectMapper json = new ObjectMapper();
    private final UUID actor = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID pipeline = UUID.randomUUID();
    private final UUID repository = UUID.randomUUID();
    private final UUID grant = UUID.randomUUID();
    private final Instant expires = Instant.parse("2026-12-20T00:10:00Z");
    private final DraftPrAdmission.Scope scope = new DraftPrAdmission.Scope(
            actor, workspace, board, task, pipeline, "789", 2, "f".repeat(40),
            repository, 456L, 123L, "org/repo", 1L, 1L, grant, expires);

    @Test
    void fetchesOnlyReferencedRegularFileBytesThroughFixedGetPaths() throws Exception {
        byte[] content = "hello world\n".getBytes(StandardCharsets.UTF_8);
        List<String> paths = new ArrayList<>();
        List<String> requestedBodies = new ArrayList<>();
        DraftPrBaseClient client = new DraftPrBaseClient((path, token, body, timeout) -> {
            assertThat(token).isEqualTo(TOKEN);
            assertThat(timeout).isNotNull();
            paths.add(path);
            requestedBodies.add(body);
            return reply(path, content, false, "100644", true, true, 456L, false);
        });

        DraftPrBaseClient.Base base = client.fetch(scope, TOKEN, List.of("src/a.txt"));

        assertThat(base.branch()).isEqualTo(BASE_BRANCH);
        assertThat(base.baseSha()).isEqualTo(BRANCH_SHA);
        assertThat(base.baseTreeSha()).isEqualTo(TREE_SHA);
        assertThat(base.files().get("src/a.txt")).isEqualTo(content);
        assertThat(paths).containsExactly(
                "/repos/org/repo",
                "/repos/org/repo/git/ref/heads/main",
                "/repos/org/repo/git/commits/" + BRANCH_SHA,
                "/repos/org/repo/git/trees/" + TREE_SHA + "?recursive=1",
                "/repos/org/repo/git/blobs/" + BLOB_SHA);
        assertThat(requestedBodies).containsOnlyNulls();
    }

    @Test
    void rejectsTruncatedTreesSymlinksMissingPathsAndParentMismatches() throws Exception {
        assertUnusable(client(false, "120000", true, true, false));
        assertUnusable(client(true, "100644", true, true, false));
        assertUnusable(client(false, "100644", false, true, false));
        assertUnusable(client(false, "100644", true, false, false));
        assertUnusable(client(false, "100644", true, true, true));
        assertUnusable(client(false, "100644", true, true, false, true));
    }

    @Test
    void rejectsOversizeBlobWithoutTruncation() throws Exception {
        byte[] tooLarge = new byte[524_289];
        DraftPrBaseClient client = clientForBlob(tooLarge, false);

        assertUnusable(client);
    }

    @Test
    void rejectsBlobBytesThatDoNotMatchTheExactTreeEntry() {
        assertUnusable(clientForBlob("hello wor1d\n".getBytes(StandardCharsets.UTF_8), false));
    }

    @ParameterizedTest
    @CsvSource({"120000, blob", "160000, commit"})
    void rejectsPathsBeneathSymlinksAndGitlinksBeforeReadingAnyBlob(String mode, String type) {
        DraftPrBaseClient client = new DraftPrBaseClient((path, token, body, timeout) -> {
            assertThat(path).doesNotContain("/git/blobs/");
            if (path.contains("/git/trees/")) {
                String payload = tree(false, "100644", true, true)
                        .replace("\"040000\",\"type\":\"tree\"", "\"" + mode + "\",\"type\":\"" + type + "\"");
                return new GitHubAppTransport.Reply(json.readTree(payload), false);
            }
            return reply(path, new byte[0], false, "100644", true, true, 456L, false);
        });

        assertUnusable(client);
    }

    private void assertUnusable(DraftPrBaseClient client) {
        assertThatThrownBy(() -> client.fetch(scope, TOKEN, List.of("src/a.txt")))
                .isInstanceOfSatisfying(DraftPrPreviewException.class, failure -> {
                    assertThat(failure.status().value()).isEqualTo(422);
                    assertThat(failure.code()).isEqualTo("DRAFT_PATCH_UNUSABLE");
                });
    }

    private DraftPrBaseClient clientForBlob(byte[] content, boolean truncated) {
        return new DraftPrBaseClient((path, token, body, timeout) ->
                reply(path, content, truncated, "100644", true, true, 456L, false));
    }

    private DraftPrBaseClient client(boolean truncated, String mode, boolean parent,
            boolean wanted, boolean badRemote) throws Exception {
        return client(truncated, mode, parent, wanted, badRemote, false);
    }

    private DraftPrBaseClient client(boolean truncated, String mode, boolean parent,
            boolean wanted, boolean badRemote, boolean badRef) throws Exception {
        byte[] content = "hello\n".getBytes(StandardCharsets.UTF_8);
        return new DraftPrBaseClient((path, token, body, timeout) -> {
            assertThat(body).isNull();
            return reply(path, content, truncated, mode, parent, wanted,
                    badRemote ? 999L : 456L, badRef);
        });
    }

    private GitHubAppTransport.Reply reply(String path, byte[] content, boolean truncated,
            String mode, boolean includeParent, boolean includeWanted,
            long repositoryId, boolean mismatchedRef) throws IOException {
        String reply;
        if ("/repos/org/repo".equals(path)) {
            reply = """
                    {"id":%d,"full_name":"org/repo","default_branch":"%s"}
                    """.formatted(repositoryId, BASE_BRANCH);
        } else if (("/repos/org/repo/git/ref/heads/" + BASE_BRANCH).equals(path)) {
            String ref = mismatchedRef ? "refs/heads/other" : "refs/heads/" + BASE_BRANCH;
            reply = """
                    {"ref":"%s","object":{"sha":"%s","type":"commit"}}
                    """.formatted(ref, BRANCH_SHA);
        } else if (("/repos/org/repo/git/commits/" + BRANCH_SHA).equals(path)) {
            reply = """
                    {"sha":"%s","tree":{"sha":"%s"}}
                    """.formatted(BRANCH_SHA, TREE_SHA);
        } else if (("/repos/org/repo/git/trees/" + TREE_SHA + "?recursive=1").equals(path)) {
            reply = tree(truncated, mode, includeParent, includeWanted);
        } else if (("/repos/org/repo/git/blobs/" + BLOB_SHA).equals(path)) {
            reply = blob(content);
        } else {
            throw new AssertionError("Unexpected path");
        }
        return new GitHubAppTransport.Reply(json.readTree(reply), false);
    }

    private String tree(boolean truncated, String mode, boolean includeParent, boolean includeWanted) {
        List<String> entries = new ArrayList<>();
        if (includeParent) {
            entries.add("""
                    {"path":"src","mode":"040000","type":"tree","sha":"%s"}
                    """.formatted("e".repeat(40)).trim());
        }
        if (includeWanted) {
            entries.add("""
                    {"path":"src/a.txt","mode":"%s","type":"blob","sha":"%s"}
                    """.formatted(mode, BLOB_SHA).trim());
        }
        entries.add("""
                {"path":"other","mode":"120000","type":"blob","sha":"%s"}
                """.formatted("1".repeat(40)).trim());
        entries.add("""
                {"path":"vendor","mode":"160000","type":"commit","sha":"%s"}
                """.formatted("2".repeat(40)).trim());
        return """
                {"sha":"%s","truncated":%b,"tree":[%s]}
                """.formatted(TREE_SHA, truncated, String.join(",", entries));
    }

    private String blob(byte[] content) {
        return """
                {"sha":"%s","size":%d,"encoding":"base64","content":"%s"}
                """.formatted(BLOB_SHA, content.length,
                Base64.getEncoder().encodeToString(content));
    }
}
