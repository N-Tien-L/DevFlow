package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.DraftPrSuggestion;
import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.devflow.common.security.AuthenticatedActor;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class DraftPrFinalFlowTest {
    private static final String ORIGIN = "https://devflow.example.org";
    private static final String BROWSER_COOKIE = "__Host-df-app-browser";
    private static final String GRANT_COOKIE = "__Host-df-app-grant";
    private static final String BROWSER = "b".repeat(43);
    private static final String GRANT_HANDLE = "g".repeat(43);
    private static final String TOKEN = "scoped-provider-token";
    private static final String READ_TOKEN = "read-only-provider-token";
    private static final String REPO = "org/repo";
    private static final String BASE_BRANCH = "main";
    private static final String BASE_SHA = "a".repeat(40);
    private static final String BASE_TREE = "b".repeat(40);
    private static final String NEW_TREE = "c".repeat(40);
    private static final String COMMIT_SHA = "d".repeat(40);
    private static final String PARENT_TREE = "e".repeat(40);
    private static final String PULL_REQUEST_URL = "https://github.com/org/repo/pull/17";
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");
    private static final byte[] BASE_BYTES = "café\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] REVIEWED_BYTES = "naïve\n".getBytes(StandardCharsets.UTF_8);
    private static final String BASE_BLOB = blobSha(BASE_BYTES);
    private static final String REVIEWED_BLOB = blobSha(REVIEWED_BYTES);
    private static final String DIFF = """
            diff --git a/src/a.txt b/src/a.txt
            index 1234..5678 100644
            --- a/src/a.txt
            +++ b/src/a.txt
            @@ -1 +1 @@
            -café
            +naïve
            """;
    private static final String REPO_PATH = "/repos/org/repo";
    private static final String TREE_WRITE_PATH = REPO_PATH + "/git/trees";
    private static final String COMMIT_WRITE_PATH = REPO_PATH + "/git/commits";
    private static final String REF_WRITE_PATH = REPO_PATH + "/git/refs";
    private static final String PULL_WRITE_PATH = REPO_PATH + "/pulls";

    private final ObjectMapper json = new ObjectMapper();
    private final UUID actor = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final UUID workspace = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private final UUID board = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private final UUID task = UUID.fromString("00000000-0000-0000-0000-000000000004");
    private final UUID pipeline = UUID.fromString("00000000-0000-0000-0000-000000000005");
    private final UUID repository = UUID.fromString("00000000-0000-0000-0000-000000000006");
    private final UUID flow = UUID.fromString("00000000-0000-0000-0000-000000000007");

    private JdbcTemplate jdbc;
    private GitHubScript script;
    private DraftPrAdmission admission;
    private DraftPrAdmission.Admitted admitted;
    private AiServiceApi ai;
    private AuthApi auth;
    private Clock clock;
    private GitHubAppInstallationTokens readTokens;
    private MockMvc mvc;
    private Authentication authentication;
    private DraftPrAdmission.Scope scope;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        jdbc = new JdbcTemplate(dataSource);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        jdbc.execute("""
                CREATE TABLE github_app_flows(id UUID PRIMARY KEY, actor_id UUID NOT NULL, workspace_id UUID NOT NULL,
                    expires_at TIMESTAMP WITH TIME ZONE NOT NULL, repository_id UUID NOT NULL,
                    task_id UUID NOT NULL, UNIQUE(id,expires_at,repository_id,task_id))
                """);
        jdbc.execute("""
                CREATE TABLE github_draft_previews(id UUID PRIMARY KEY, flow_id UUID NOT NULL,
                    repository_id UUID NOT NULL, task_id UUID NOT NULL,
                    grant_expires_at TIMESTAMP WITH TIME ZONE NOT NULL, pipeline_id UUID NOT NULL,
                    run_attempt INTEGER NOT NULL, binding_revision BIGINT NOT NULL,
                    opt_in_revision BIGINT NOT NULL, base_ref VARCHAR(1024) NOT NULL,
                    base_sha VARCHAR(40) NOT NULL, base_tree_sha VARCHAR(40) NOT NULL,
                    digest VARCHAR(64) NOT NULL, file_count SMALLINT NOT NULL,
                    diff_bytes INTEGER NOT NULL, patch_envelope BYTEA,
                    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    FOREIGN KEY(flow_id,grant_expires_at,repository_id,task_id)
                        REFERENCES github_app_flows(id,expires_at,repository_id,task_id))
                """);
        jdbc.execute("""
                CREATE TABLE github_draft_operations(id UUID PRIMARY KEY, preview_id UUID NOT NULL UNIQUE,
                    workspace_id UUID NOT NULL, repository_id UUID NOT NULL, task_id UUID NOT NULL,
                    actor_id UUID NOT NULL, binding_revision BIGINT NOT NULL, base_sha VARCHAR(40) NOT NULL,
                    expected_tree_sha VARCHAR(40), expected_commit_sha VARCHAR(40), pr_number BIGINT, base_ref VARCHAR(1024), digest VARCHAR(64),
                    pr_url VARCHAR(320), reconciliation_from VARCHAR(32),
                    stage VARCHAR(32) NOT NULL, lease_epoch BIGINT NOT NULL DEFAULT 0,
                    lease_until TIMESTAMP WITH TIME ZONE, created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    resume_until TIMESTAMP WITH TIME ZONE NOT NULL, terminal_at TIMESTAMP WITH TIME ZONE)
                """);

        jdbc.execute("""
                CREATE TABLE repositories(id UUID PRIMARY KEY, workspace_id UUID, board_id UUID,
                    name VARCHAR(255), remote_repo_id VARCHAR(30), repository_url VARCHAR(255),
                    provider VARCHAR(20), connection_mode VARCHAR(20), app_access VARCHAR(20),
                    installation_id BIGINT, binding_revision BIGINT, opt_in_revision BIGINT, draft_enabled BOOLEAN)
                """);
        jdbc.update("""
                INSERT INTO repositories VALUES (?,?,?,?,?,?,'GITHUB','APP','ACTIVE',123,1,1,true)
                """, repository, workspace, board, REPO, "456", "https://github.com/" + REPO);

        Instant grantExpiresAt = NOW.plusSeconds(600);
        scope = new DraftPrAdmission.Scope(actor, workspace, board, task, pipeline, "789", 2,
                "f".repeat(40), repository, 456L, 123L, REPO, 1L, 1L, flow, grantExpiresAt);
        jdbc.update("""
                INSERT INTO github_app_flows(id,actor_id,workspace_id,expires_at,repository_id,task_id)
                VALUES (?,?,?,?,?,?)
                """, flow, actor, workspace, Timestamp.from(grantExpiresAt), repository, task);

        clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW);
        GitHubAppOAuthConfig oauth = new GitHubAppOAuthConfig(true, ORIGIN, "devflow-test", "Iv1.test",
                "synthetic-client-secret", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");

        admission = mock(DraftPrAdmission.class);
        admitted = mock(DraftPrAdmission.Admitted.class);
        when(admission.admit(any(DraftPrAdmission.Request.class))).thenReturn(admitted);
        when(admitted.scope()).thenReturn(scope);
        when(admitted.credential()).thenReturn(TOKEN);

        ai = mock(AiServiceApi.class);
        when(ai.suggestDraftPr(actor, task, pipeline))
                .thenReturn(new DraftPrSuggestion(workspace, task, pipeline.toString(), "789", 2, DIFF));

        script = new GitHubScript();
        DraftPrBaseClient baseClient = new DraftPrBaseClient(script);
        DraftPrPreviewStore previewStore = new DraftPrPreviewStore(
                jdbc, transactions, admission, oauth, clock);
        DraftPrPreviewService previewService = new DraftPrPreviewService(
                admission, ai, baseClient, previewStore, new SimpleMeterRegistry());

        DraftPrOperationStore operations = new DraftPrOperationStore(
                jdbc, transactions, admission, clock);
        DraftPrConfirmationService confirmations = new DraftPrConfirmationService(
                jdbc, transactions, admission, operations, oauth, clock);
        DraftPrGitObjects gitObjects = new DraftPrGitObjects(script);
        DraftPrPublishClient publisher = new DraftPrPublishClient(gitObjects, script);
        auth = mock(AuthApi.class);
        when(auth.currentActiveBrowserFamily(actor)).thenReturn(Optional.of(UUID.randomUUID()));
        when(auth.isWorkspaceMember(actor, workspace)).thenReturn(true);
        BoardApi boards = mock(BoardApi.class);
        when(boards.findTaskContext(task)).thenReturn(Optional.of(new TaskContext(workspace, board, null, true)));
        readTokens = mock(GitHubAppInstallationTokens.class);
        var key = new GitHubAppInstallationTokens.CacheKey(workspace, repository, 1L,
                new GitHubPullRequestAppProperties.Binding(456L, 123L),
                GitHubAppInstallationTokens.Scope.PULL_REQUESTS);
        when(readTokens.token(eq(key), any(), any(), any())).thenReturn(READ_TOKEN);
        var readBindings = new GitHubReadBindings(jdbc, readTokens, true, script);
        var recoveryStore = new DraftPrRecoveryStore(jdbc, transactions, admission, clock);
        var recovery = new DraftPrRecoveryService(admission, new DraftPrRecoveryClient(script),
                recoveryStore, jdbc, oauth, clock, new SimpleMeterRegistry(), auth, boards, readBindings, transactions);
        DraftPrPublishService publishService = new DraftPrPublishService(
                confirmations, operations, admission, gitObjects, publisher,
                new GitCiReadRateLimiter(100, 60), clock, new SimpleMeterRegistry(), recovery);

        mvc = MockMvcBuilders.standaloneSetup(
                        new DraftPrPreviewController(previewService, oauth),
                        new DraftPrPublishController(publishService, oauth))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(
                        Jackson2ObjectMapperBuilder.json()
                                .featuresToDisable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                                .build()))
                .build();

        AuthenticatedActor principal = mock(AuthenticatedActor.class);
        when(principal.userId()).thenReturn(actor);
        authentication = mock(Authentication.class);
        when(authentication.isAuthenticated()).thenReturn(true);
        when(authentication.getPrincipal()).thenReturn(principal);
    }

    @Test
    void createsDurablePreviewAndPublishesOneVerifiedDraftWithoutReplay() throws Exception {
        CreatedPreview created = createPreview();
        UUID previewId = created.id();
        String digest = created.digest();

        assertThat(script.mutations()).isEmpty();
        assertThat(script.requests()).hasSize(5);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM github_draft_previews WHERE id=?", Long.class, previewId))
                .isEqualTo(1L);
        assertThat(operationCount()).isZero();

        int requestsBeforeRejectedConfirmation = script.requests().size();
        MvcResult stale = mvc.perform(scopedPost(confirmUrl(previewId),
                        "{\"digest\":\"" + "0".repeat(64) + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        assertThat(body(stale).path("code").asText()).isEqualTo("DRAFT_PREVIEW_STALE");
        assertThat(script.requests()).hasSize(requestsBeforeRejectedConfirmation);
        assertThat(script.mutations()).isEmpty();
        assertThat(operationCount()).isZero();

        MvcResult confirmed = mvc.perform(scopedPost(confirmUrl(previewId),
                        "{\"digest\":\"" + digest + "\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andReturn();
        JsonNode confirmedBody = body(confirmed);
        assertThat(confirmedBody.path("stage").asText()).isEqualTo("SUCCEEDED");
        assertThat(confirmedBody.path("pullRequestNumber").asLong()).isEqualTo(17L);
        assertThat(confirmedBody.path("pullRequestUrl").asText()).isEqualTo(PULL_REQUEST_URL);
        assertThat(confirmedBody.path("succeeded").asBoolean()).isTrue();

        String operationId = script.operationId();
        assertThat(operationId).isNotNull();
        assertThat(confirmedBody.path("operationId").asText()).isEqualTo(operationId);
        assertThat(script.mutations()).hasSize(4);
        assertThat(script.mutationPaths()).containsExactly(
                TREE_WRITE_PATH, COMMIT_WRITE_PATH, REF_WRITE_PATH, PULL_WRITE_PATH);
        for (String mutationBody : script.mutationBodies()) {
            assertThat(mutationBody).doesNotContain("\"force\"");
        }
        assertThat(script.pullCalls()).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT stage FROM github_draft_operations WHERE preview_id=?",
                String.class, previewId)).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject(
                "SELECT pr_number FROM github_draft_operations WHERE preview_id=?",
                Long.class, previewId)).isEqualTo(17L);
        assertThat(jdbc.queryForObject(
                "SELECT expected_tree_sha FROM github_draft_operations WHERE preview_id=?",
                String.class, previewId)).isEqualTo(NEW_TREE);
        assertThat(jdbc.queryForObject(
                "SELECT expected_commit_sha FROM github_draft_operations WHERE preview_id=?",
                String.class, previewId)).isEqualTo(COMMIT_SHA);

        int requestsAfterConfirmation = script.requests().size();
        MvcResult duplicate = mvc.perform(scopedPost(confirmUrl(previewId),
                        "{\"digest\":\"" + digest + "\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        assertThat(body(duplicate).path("stage").asText()).isEqualTo("SUCCEEDED");
        assertThat(body(duplicate).path("pullRequestUrl").asText()).isEqualTo(PULL_REQUEST_URL);
        assertThat(script.requests()).hasSize(requestsAfterConfirmation);
        assertThat(script.mutations()).hasSize(4);
        assertThat(operationCount()).isEqualTo(1L);

        jdbc.update("DELETE FROM github_draft_previews WHERE id=?", previewId);
        MvcResult statusResult = mvc.perform(statusWithoutGrant(statusUrl(previewId)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andReturn();
        JsonNode statusBody = body(statusResult);
        assertThat(statusBody.path("stage").asText()).isEqualTo("SUCCEEDED");
        assertThat(statusBody.path("pullRequestNumber").asLong()).isEqualTo(17L);
        assertThat(statusBody.path("pullRequestUrl").asText()).isEqualTo(PULL_REQUEST_URL);
        assertThat(statusBody.path("succeeded").asBoolean()).isTrue();
        assertThat(script.requests()).hasSize(requestsAfterConfirmation);
        assertThat(script.pullCalls()).isEqualTo(1);
    }

    @Test
    void latestReturnsOnlyScopedMetadataAndPrefersTheOperation() throws Exception {
        String latest = previewUrl() + "/latest";
        mvc.perform(statusWithoutGrant(latest))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", "no-store"));

        CreatedPreview first = createPreview();
        JsonNode candidate = body(mvc.perform(statusWithoutGrant(latest))
                .andExpect(status().isOk()).andReturn());
        assertThat(candidate.path("previewId").asText()).isEqualTo(first.id().toString());
        assertThat(candidate.path("operationId").isNull()).isTrue();
        assertThat(candidate.path("digest").isNull()).isTrue();
        assertThat(candidate.has("diff")).isFalse();
        assertThat(script.mutations()).isEmpty();

        script.rateLimitedPath = PULL_WRITE_PATH;
        mvc.perform(scopedPost(confirmUrl(first.id()), digestBody(first)))
                .andExpect(status().isTooManyRequests());
        when(clock.instant()).thenReturn(NOW.plusSeconds(1));
        createPreview();
        JsonNode recoverable = body(mvc.perform(statusWithoutGrant(latest))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn());
        assertThat(recoverable.path("previewId").asText()).isEqualTo(first.id().toString());
        assertThat(recoverable.path("stage").asText()).isEqualTo("REF_READY");
        assertThat(recoverable.path("digest").asText()).isEqualTo(first.digest());
        assertThat(recoverable.has("patch")).isFalse();
        assertThat(script.pullCalls()).isEqualTo(1);

        UUID foreignActor = UUID.randomUUID();
        AuthenticatedActor foreignPrincipal = mock(AuthenticatedActor.class);
        when(foreignPrincipal.userId()).thenReturn(foreignActor);
        Authentication foreign = mock(Authentication.class);
        when(foreign.isAuthenticated()).thenReturn(true);
        when(foreign.getPrincipal()).thenReturn(foreignPrincipal);
        when(auth.currentActiveBrowserFamily(foreignActor)).thenReturn(Optional.of(UUID.randomUUID()));
        when(auth.isWorkspaceMember(foreignActor, workspace)).thenReturn(true);
        mvc.perform(get(latest).principal(foreign)).andExpect(status().isNoContent());
        mvc.perform(get(statusUrl(first.id())).principal(foreign)).andExpect(status().isNotFound());

        when(auth.isWorkspaceMember(actor, workspace)).thenReturn(false);
        mvc.perform(statusWithoutGrant(latest)).andExpect(status().isNotFound());
        mvc.perform(statusWithoutGrant(statusUrl(first.id()))).andExpect(status().isNotFound());
    }

    @Test
    void lostPullResponseIsVerifiedAfterExpiryAndPatchPurgeWithoutReplay() throws Exception {
        CreatedPreview created = createPreview();
        script.ambiguousPull(true);
        script.pullExists = true;
        mvc.perform(scopedPost(confirmUrl(created.id()), digestBody(created)))
                .andExpect(status().isServiceUnavailable());

        when(clock.instant()).thenReturn(NOW.plusSeconds(601));
        jdbc.update("DELETE FROM github_draft_previews WHERE id=?", created.id());
        script.movedBase = true;
        JsonNode observed = body(mvc.perform(statusWithoutGrant(statusUrl(created.id())))
                .andExpect(status().isOk()).andReturn());
        assertThat(observed.path("pullRequestUrl").asText()).isEqualTo(PULL_REQUEST_URL);
        assertThat(observed.path("stage").asText()).isEqualTo("SUCCEEDED");
        assertThat(script.pullCalls()).isEqualTo(1);
        int requests = script.requests().size();

        String confirm = confirmUrl(created.id());
        for (String path : List.of(confirm, previewUrl() + "/" + created.id() + "/resume")) {
            JsonNode duplicate = body(mvc.perform(post(path).principal(authentication)
                            .contentType(MediaType.APPLICATION_JSON).content(digestBody(created)))
                    .andExpect(status().isOk()).andReturn());
            assertThat(duplicate.path("pullRequestUrl").asText()).isEqualTo(PULL_REQUEST_URL);
        }
        assertThat(script.requests()).hasSize(requests);

        when(auth.isWorkspaceMember(actor, workspace)).thenReturn(false);
        mvc.perform(statusWithoutGrant(statusUrl(created.id()))).andExpect(status().isNotFound());
        assertThat(script.requests()).hasSize(requests);
    }

    @Test
    void recoversExactRefAfterLostResponseAndCreatesOnePullRequest() throws Exception {
        CreatedPreview created = createPreview();
        script.ambiguousRef = true;
        mvc.perform(scopedPost(confirmUrl(created.id()), digestBody(created)))
                .andExpect(status().isServiceUnavailable());
        assertThat(operationStage(created.id())).isEqualTo("RECONCILIATION_REQUIRED");

        mvc.perform(scopedPost(previewUrl() + "/" + created.id() + "/resume", digestBody(created)))
                .andExpect(status().isOk());
        assertThat(script.mutationPaths()).containsExactly(
                TREE_WRITE_PATH, COMMIT_WRITE_PATH, REF_WRITE_PATH, PULL_WRITE_PATH);
        assertThat(operationStage(created.id())).isEqualTo("SUCCEEDED");
    }

    @ParameterizedTest
    @CsvSource({"524286,524287,true", "524287,524288,true", "524288,524289,false"})
    void enforcesPerFileBoundThroughRealBlobReaderAndProductionPublisher(
            int baseSize, int finalSize, boolean accepted) throws Exception {
        byte[] base = largeFile(baseSize);
        byte[] reviewed = Arrays.copyOf(base, base.length + 1);
        reviewed[reviewed.length - 1] = 'a';
        assertThat(reviewed).hasSize(finalSize);
        int line = 1;
        for (byte value : base) {
            if (value == '\n') {
                line++;
            }
        }
        String diff = "--- a/src/a.txt\n+++ b/src/a.txt\n@@ -" + line + " +" + line
                + " @@\n-a\n\\ No newline at end of file\n+aa\n\\ No newline at end of file\n";
        script.configureContents(base, reviewed);
        when(ai.suggestDraftPr(actor, task, pipeline))
                .thenReturn(new DraftPrSuggestion(workspace, task, pipeline.toString(), "789", 2, diff));

        if (!accepted) {
            MvcResult failure = mvc.perform(scopedPost(previewUrl(),
                            "{\"pipelineId\":\"" + pipeline + "\"}"))
                    .andExpect(status().isUnprocessableEntity())
                    .andReturn();
            assertThat(body(failure).path("code").asText()).isEqualTo("DRAFT_PATCH_UNUSABLE");
            assertThat(script.requests().stream().anyMatch(call -> call.path().contains("/git/blobs/"))).isTrue();
            assertThat(previewCount()).isZero();
            assertThat(operationCount()).isZero();
            assertThat(script.mutations()).isEmpty();
            return;
        }

        MvcResult created = mvc.perform(scopedPost(previewUrl(),
                        "{\"pipelineId\":\"" + pipeline + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode payload = body(created);
        UUID previewId = UUID.fromString(payload.path("id").asText());
        String digest = payload.path("digest").asText();
        mvc.perform(scopedPost(confirmUrl(previewId), "{\"digest\":\"" + digest + "\"}"))
                .andExpect(status().isOk());
        assertThat(operationCount()).isEqualTo(1L);
        assertThat(script.mutations()).hasSize(4);
        assertThat(operationStage(previewId)).isEqualTo("SUCCEEDED");
    }

    @Test
    void changedDefaultBranchBlocksPublicationBeforeAnyWrite() throws Exception {
        CreatedPreview created = createPreview();
        script.defaultBranch = "trunk";

        MvcResult failure = mvc.perform(scopedPost(confirmUrl(created.id()), digestBody(created)))
                .andExpect(status().isConflict())
                .andReturn();

        assertThat(body(failure).path("code").asText()).isEqualTo("DRAFT_PREVIEW_STALE");
        assertThat(script.mutations()).isEmpty();
        assertThat(operationStage(created.id())).isEqualTo("CLAIMED");
    }

    @Test
    void observedPrBaseDriftPreservesLinkAsWarningWithoutAnotherWrite() throws Exception {
        CreatedPreview created = createPreview();
        script.pullExists = true;
        script.pullResponseBaseSha = "9".repeat(40);

        mvc.perform(scopedPost(confirmUrl(created.id()), digestBody(created)))
                .andExpect(status().isServiceUnavailable());
        assertThat(script.pullCalls()).isEqualTo(1);
        assertThat(script.mutations()).hasSize(4);
        assertThat(operationStage(created.id())).isEqualTo("RECONCILIATION_REQUIRED");

        JsonNode observed = body(mvc.perform(statusWithoutGrant(statusUrl(created.id())))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(observed.path("stage").asText()).isEqualTo("SUCCEEDED");
        assertThat(observed.path("pullRequestUrl").asText()).isEqualTo(PULL_REQUEST_URL);
        assertThat(observed.path("baseDrift").asBoolean()).isTrue();
        assertThat(script.pullCalls()).isEqualTo(1);
        assertThat(script.mutations()).hasSize(4);
    }

    @Test
    void expiredDefinitivelyRejectedOperationAllowsFreshReviewButNeverReplays() throws Exception {
        CreatedPreview first = createPreview();
        script.rejectedPath = TREE_WRITE_PATH;
        MvcResult rejected = mvc.perform(scopedPost(confirmUrl(first.id()), digestBody(first)))
                .andExpect(status().isConflict())
                .andReturn();
        assertThat(body(rejected).path("code").asText()).isEqualTo("DRAFT_PR_PROVIDER_REJECTED");
        assertThat(operationStage(first.id())).isEqualTo("CLAIMED");
        int mutationsAfterRejection = script.mutations().size();

        when(clock.instant()).thenReturn(NOW.plusSeconds(601));
        JsonNode expired = body(mvc.perform(statusWithoutGrant(previewUrl() + "/latest"))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(expired.path("previewId").asText()).isEqualTo(first.id().toString());
        assertThat(expired.path("stage").asText()).isEqualTo("CLAIMED");
        assertThat(expired.path("canStartNewPreview").asBoolean()).isTrue();
        assertThat(expired.path("resolutionRequired").asBoolean()).isFalse();

        script.rejectedPath = null;
        UUID freshFlow = UUID.randomUUID();
        Instant freshGrant = NOW.plusSeconds(1201);
        jdbc.update("""
                INSERT INTO github_app_flows(id,actor_id,workspace_id,expires_at,repository_id,task_id)
                VALUES (?,?,?,?,?,?)
                """, freshFlow, actor, workspace, Timestamp.from(freshGrant), repository, task);
        scope = new DraftPrAdmission.Scope(actor, workspace, board, task, pipeline, "789", 2,
                "f".repeat(40), repository, 456L, 123L, REPO, 1L, 1L, freshFlow, freshGrant);
        when(admitted.scope()).thenReturn(scope);

        CreatedPreview fresh = createPreview();
        assertThat(fresh.id()).isNotEqualTo(first.id());
        assertThat(operationCount()).isEqualTo(1L);

        JsonNode latest = body(mvc.perform(statusWithoutGrant(previewUrl() + "/latest"))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(latest.path("previewId").asText()).isEqualTo(fresh.id().toString());
        assertThat(latest.path("operationId").isNull()).isTrue();
        assertThat(latest.path("priorOperation").path("previewId").asText())
                .isEqualTo(first.id().toString());
        assertThat(latest.path("priorOperation").path("stage").asText()).isEqualTo("CLAIMED");

        JsonNode oldOutcome = body(mvc.perform(statusWithoutGrant(statusUrl(first.id())))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(oldOutcome.path("stage").asText()).isEqualTo("CLAIMED");
        assertThat(oldOutcome.path("canStartNewPreview").asBoolean()).isTrue();

        MvcResult replay = mvc.perform(scopedPost(
                        previewUrl() + "/" + first.id() + "/resume", digestBody(first)))
                .andExpect(status().isConflict())
                .andReturn();
        assertThat(body(replay).path("code").asText()).isEqualTo("DRAFT_PREVIEW_STALE");
        assertThat(script.mutations()).hasSize(mutationsAfterRejection);
    }

    @Test
    void preExistingConflictingRefReturnsRecoverableConflictAndKeepsOperation() throws Exception {
        CreatedPreview created = createPreview();
        script.conflictingRef = true;

        MvcResult failure = mvc.perform(scopedPost(confirmUrl(created.id()), digestBody(created)))
                .andExpect(status().isConflict())
                .andReturn();
        assertThat(body(failure).path("code").asText()).isEqualTo("DRAFT_PR_CONFLICT");
        assertThat(operationStage(created.id())).isEqualTo("COMMIT_READY");
        assertThat(script.pullCalls()).isZero();

        JsonNode latest = body(mvc.perform(statusWithoutGrant(previewUrl() + "/latest"))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(latest.path("operationId").asText()).isNotBlank();
        assertThat(latest.path("stage").asText()).isEqualTo("COMMIT_READY");
    }

    private static byte[] largeFile(int size) {
        byte[] bytes = new byte[size];
        for (int i = 0; i < size; i++) {
            bytes[i] = (byte) (i % 2 == 0 ? 'a' : '\n');
        }
        if (bytes[size - 1] != 'a') {
            bytes[size - 2] = '\n';
            bytes[size - 1] = 'a';
        }
        return bytes;
    }

    private static String digestBody(CreatedPreview preview) {
        return "{\"digest\":\"" + preview.digest() + "\"}";
    }

    @Test
    void revocationDuringPreparatoryReadPreventsDispatch() throws Exception {
        CreatedPreview created = createPreview();
        script.beforeTreeWrite = () -> denyCurrentAdmission();
        mvc.perform(scopedPost(confirmUrl(created.id()),
                        "{\"digest\":\"" + created.digest() + "\"}"))
                .andExpect(status().isConflict());
        assertThat(script.mutations()).isEmpty();
        assertThat(operationStage(created.id())).isEqualTo("CLAIMED");
    }

    @Test
    void verifiedProviderSuccessSurvivesInFlightRevocation() throws Exception {
        CreatedPreview created = createPreview();
        script.beforePullResponse = () -> denyCurrentAdmission();
        mvc.perform(scopedPost(confirmUrl(created.id()),
                        "{\"digest\":\"" + created.digest() + "\"}"))
                .andExpect(status().isOk());
        assertThat(operationStage(created.id())).isEqualTo("SUCCEEDED");
        assertThat(script.pullCalls()).isEqualTo(1);
    }

    @Test
    void inFlightMembershipRevocationPersistsSuccessButPreventsDisclosure() throws Exception {
        CreatedPreview created = createPreview();
        script.beforePullResponse = () -> when(auth.isWorkspaceMember(actor, workspace)).thenReturn(false);
        JsonNode inaccessible = body(mvc.perform(scopedPost(confirmUrl(created.id()), digestBody(created)))
                .andExpect(status().isNotFound()).andReturn());
        assertThat(inaccessible.has("pullRequestUrl")).isFalse();
        assertThat(operationStage(created.id())).isEqualTo("SUCCEEDED");

        when(auth.isWorkspaceMember(actor, workspace)).thenReturn(true);
        JsonNode visible = body(mvc.perform(statusWithoutGrant(statusUrl(created.id())))
                .andExpect(status().isOk()).andReturn());
        assertThat(visible.path("pullRequestUrl").asText()).isEqualTo(PULL_REQUEST_URL);
        assertThat(script.pullCalls()).isEqualTo(1);
    }

    @Test
    void transientPreflightReadReleasesTheLeaseBeforeAnyEffect() throws Exception {
        CreatedPreview created = createPreview();
        script.beforeTreeWrite = () -> {
            throw new GitHubAppTransport.ProviderFailure(GitHubAppTransport.Failure.TRANSIENT);
        };
        mvc.perform(scopedPost(confirmUrl(created.id()),
                        "{\"digest\":\"" + created.digest() + "\"}"))
                .andExpect(status().isServiceUnavailable());
        assertThat(script.mutations()).isEmpty();
        assertThat(operationStage(created.id())).isEqualTo("CLAIMED");
    }

    private void denyCurrentAdmission() {
        doAnswer(invocation -> { throw GitCiReadException.draftDisabled(); })
                .when(admission).requireCurrent(any(), any());
    }

    private String operationStage(UUID previewId) {
        return jdbc.queryForObject("SELECT stage FROM github_draft_operations WHERE preview_id=?",
                String.class, previewId);
    }

    @ParameterizedTest
    @CsvSource({
        TREE_WRITE_PATH + ",CLAIMED",
        COMMIT_WRITE_PATH + ",TREE_READY",
        PULL_WRITE_PATH + ",REF_READY"
    })
    void definitiveRateLimitReleasesTheLeaseAtThePrecedingStage(String path, String stage) throws Exception {
        CreatedPreview created = createPreview();
        script.rateLimitedPath = path;
        mvc.perform(scopedPost(confirmUrl(created.id()),
                        "{\"digest\":\"" + created.digest() + "\"}"))
                .andExpect(status().isTooManyRequests());
        assertThat(script.mutationPaths()).last().isEqualTo(path);
        assertThat(operationStage(created.id())).isEqualTo(stage);
        assertThat(jdbc.queryForObject(
                "SELECT lease_until FROM github_draft_operations WHERE preview_id=?",
                Timestamp.class, created.id())).isNull();

        script.rateLimitedPath = null;
        mvc.perform(scopedPost(previewUrl() + "/" + created.id() + "/resume", digestBody(created)))
                .andExpect(status().isOk());
        assertThat(operationStage(created.id())).isEqualTo("SUCCEEDED");
        assertThat(operationCount()).isEqualTo(1);
        assertThat(script.mutationPaths()).filteredOn(path::equals).hasSize(2);
    }

    @Test
    void ambiguousPullCreationIsNotReplayedByStatus() throws Exception {
        CreatedPreview created = createPreview();
        script.ambiguousPull(true);

        MvcResult failure = mvc.perform(scopedPost(confirmUrl(created.id()),
                        "{\"digest\":\"" + created.digest() + "\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        assertThat(body(failure).path("code").asText()).isEqualTo("SERVICE_UNAVAILABLE");
        assertThat(script.mutations()).hasSize(4);
        assertThat(script.mutationPaths()).containsExactly(
                TREE_WRITE_PATH, COMMIT_WRITE_PATH, REF_WRITE_PATH, PULL_WRITE_PATH);
        assertThat(script.pullCalls()).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT stage FROM github_draft_operations WHERE preview_id=?",
                String.class, created.id())).isEqualTo("RECONCILIATION_REQUIRED");
        assertThat(jdbc.queryForObject(
                "SELECT pr_number FROM github_draft_operations WHERE preview_id=?",
                Long.class, created.id())).isNull();

        MvcResult statusResult = mvc.perform(statusWithoutGrant(statusUrl(created.id())))
                .andExpect(status().isConflict())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        assertThat(body(statusResult).path("code").asText()).isEqualTo("DRAFT_PR_CONFLICT");
        assertThat(operationStage(created.id())).isEqualTo("RECONCILIATION_REQUIRED");
        assertThat(script.pullCalls()).isEqualTo(1);
    }

    private CreatedPreview createPreview() throws Exception {
        MvcResult result = mvc.perform(scopedPost(previewUrl(),
                        "{\"pipelineId\":\"" + pipeline + "\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andReturn();
        JsonNode payload = body(result);
        assertThat(payload.path("diff").asText()).isEqualTo(DIFF);
        assertThat(payload.path("files").size()).isEqualTo(1);
        assertThat(payload.path("files").get(0).asText()).isEqualTo("src/a.txt");
        assertThat(payload.path("branch").asText()).isEqualTo(BASE_BRANCH);
        assertThat(payload.path("baseSha").asText()).isEqualTo(BASE_SHA);
        assertThat(Instant.parse(payload.path("expiresAt").asText()))
                .isEqualTo(scope.grantExpiresAt());
        String digest = payload.path("digest").asText();
        assertThat(digest).matches("[0-9a-f]{64}");
        return new CreatedPreview(UUID.fromString(payload.path("id").asText()), digest);
    }

    private MockHttpServletRequestBuilder scopedPost(String url, String content) {
        return authenticated(post(url)
                .contentType(MediaType.APPLICATION_JSON)
                .content(content)
                .header("Origin", ORIGIN)
                .header("Sec-Fetch-Site", "same-origin")
                .cookie(new Cookie(BROWSER_COOKIE, BROWSER), new Cookie(GRANT_COOKIE, GRANT_HANDLE)));
    }

    private MockHttpServletRequestBuilder statusWithoutGrant(String url) {
        return authenticated(get(url)
                .header("Origin", ORIGIN)
                .header("Sec-Fetch-Site", "same-origin")
                .cookie(new Cookie(BROWSER_COOKIE, BROWSER)));
    }

    private MockHttpServletRequestBuilder authenticated(MockHttpServletRequestBuilder builder) {
        return builder.with(request -> {
            request.setUserPrincipal(authentication);
            return request;
        });
    }

    private String previewUrl() {
        return "/api/v1/gitci/tasks/" + task + "/draft-pr-previews";
    }

    private String confirmUrl(UUID previewId) {
        return previewUrl() + "/" + previewId + "/confirm";
    }

    private String statusUrl(UUID previewId) {
        return previewUrl() + "/" + previewId + "/status";
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private long operationCount() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM github_draft_operations", Long.class);
        return count == null ? 0L : count;
    }

    private long previewCount() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM github_draft_previews", Long.class);
        return count == null ? 0L : count;
    }

    private static String blobSha(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            digest.update(("blob " + bytes.length + "\0").getBytes(StandardCharsets.US_ASCII));
            digest.update(bytes);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException failure) {
            throw new AssertionError(failure);
        }
    }

    private record CreatedPreview(UUID id, String digest) {
    }

    private static final class GitHubScript implements GitHubAppTransport.Exchange {
        private final ObjectMapper json = new ObjectMapper();
        private final List<Call> calls = new ArrayList<>();
        private String operationId;
        private boolean ambiguousPull;
        private String rateLimitedPath;
        private String rejectedPath;
        private boolean pullExists;
        private boolean ambiguousRef;
        private boolean refExists;
        private boolean conflictingRef;
        private boolean movedBase;
        private String defaultBranch = BASE_BRANCH;
        private String pullResponseBaseSha = BASE_SHA;
        private byte[] baseBytes = BASE_BYTES.clone();
        private byte[] reviewedBytes = REVIEWED_BYTES.clone();
        private String baseBlob = BASE_BLOB;
        private String reviewedBlob = REVIEWED_BLOB;
        private Runnable beforeTreeWrite;
        private Runnable beforePullResponse;

        void ambiguousPull(boolean value) {
            ambiguousPull = value;
        }

        void configureContents(byte[] base, byte[] reviewed) {
            baseBytes = base.clone();
            reviewedBytes = reviewed.clone();
            baseBlob = blobSha(baseBytes);
            reviewedBlob = blobSha(reviewedBytes);
        }

        String operationId() {
            return operationId;
        }

        List<Call> requests() {
            return List.copyOf(calls);
        }

        List<Call> mutations() {
            return calls.stream().filter(call -> call.body() != null).toList();
        }

        List<String> mutationPaths() {
            return mutations().stream().map(Call::path).toList();
        }

        List<String> mutationBodies() {
            return mutations().stream().map(Call::body).toList();
        }

        long pullCalls() {
            return mutations().stream().filter(call -> PULL_WRITE_PATH.equals(call.path())).count();
        }

        @Override
        public GitHubAppTransport.Reply exchange(String path, String credential, String body,
                Duration timeout) throws IOException {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            if (READ_TOKEN.equals(credential)) {
                assertThat(body).isNull();
                assertThat(path).startsWith(REPO_PATH + "/pulls?");
            } else {
                assertThat(credential).isEqualTo(TOKEN);
            }
            assertThat(timeout).isNotNull();
            assertThat(timeout.toNanos()).isPositive();
            calls.add(new Call(path, body));
            return body == null ? read(path) : mutate(path, body);
        }

        private GitHubAppTransport.Reply mutate(String path, String body) throws IOException {
            if (path.equals(rejectedPath)) {
                throw new GitHubAppTransport.ProviderFailure(GitHubAppTransport.Failure.REJECTED);
            }
            if (path.equals(rateLimitedPath)) {
                throw new GitHubAppTransport.ProviderFailure(GitHubAppTransport.Failure.QUOTA);
            }
            if (TREE_WRITE_PATH.equals(path)) {
                assertThat(body).isEqualTo(treeBody());
                return reply("{\"sha\":\"" + NEW_TREE + "\"}");
            }
            if (COMMIT_WRITE_PATH.equals(path) && !path.endsWith("/" + BASE_SHA)) {
                captureCommit(body);
                return reply(commitReplyJson());
            }
            if (REF_WRITE_PATH.equals(path)) {
                assertThat(operationId).isNotNull();
                assertThat(body).isEqualTo(refBody(operationId));
                refExists = true;
                if (ambiguousRef) {
                    throw new IOException("Stub lost the ref response");
                }
                return reply(refJson(operationId));
            }
            if (PULL_WRITE_PATH.equals(path)) {
                assertThat(operationId).isNotNull();
                assertThat(body).isEqualTo(pullBody(operationId));
                if (ambiguousPull) {
                    throw new GitHubAppTransport.ProviderFailure(
                            GitHubAppTransport.Failure.TRANSIENT);
                }
                if (beforePullResponse != null) beforePullResponse.run();
                return reply(pullResponseJson(operationId));
            }
            throw new AssertionError("Unexpected mutation path " + path);
        }

        private void captureCommit(String body) throws IOException {
            JsonNode payload = json.readTree(body);
            String message = payload.path("message").textValue();
            assertThat(message).isNotNull().startsWith("DevFlow draft ");
            String candidate = message.substring("DevFlow draft ".length());
            assertThat(UUID.fromString(candidate).toString()).isEqualTo(candidate);
            if (operationId != null) {
                assertThat(candidate).isEqualTo(operationId);
            }
            operationId = candidate;
            assertThat(body).isEqualTo(commitBody(candidate));
        }

        private GitHubAppTransport.Reply read(String path) throws IOException {
            if (REPO_PATH.equals(path)) {
                return reply(repositoryJson());
            }
            if (path.startsWith(REPO_PATH + "/pulls?")) {
                assertThat(path).contains("state=all", "head=org%3Adevflow%2Fdraft-pr%2F", "base=main");
                if (operationId == null) {
                    assertThat(pullExists).isFalse();
                    return reply("[]");
                }
                assertThat(path).contains("head=org%3Adevflow%2Fdraft-pr%2F" + operationId);
                String pull = pullResponseJson(operationId);
                return reply(pullExists ? "[" + (movedBase ? pull.replace(BASE_SHA, "9".repeat(40)) : pull) + "]" : "[]");
            }
            if ((REPO_PATH + "/git/matching-refs/heads/" + BASE_BRANCH).equals(path)) {
                return reply("[" + baseRefJson() + "]");
            }
            if ((REPO_PATH + "/git/trees/" + NEW_TREE).equals(path)) {
                return reply(treeJson(NEW_TREE, reviewedBlob));
            }
            if ((REPO_PATH + "/git/ref/heads/" + BASE_BRANCH).equals(path)) {
                return reply(baseRefJson());
            }
            if ((REPO_PATH + "/git/commits/" + BASE_SHA).equals(path)) {
                return reply(baseCommitJson());
            }
            if ((REPO_PATH + "/git/trees/" + BASE_TREE + "?recursive=1").equals(path)) {
                if (beforeTreeWrite != null) beforeTreeWrite.run();
                return reply(treeJson(BASE_TREE, baseBlob));
            }
            if ((REPO_PATH + "/git/blobs/" + baseBlob).equals(path)) {
                return reply(blobJson());
            }
            if ((REPO_PATH + "/git/trees/" + NEW_TREE + "?recursive=1").equals(path)) {
                return reply(treeJson(NEW_TREE, reviewedBlob));
            }
            if ((REPO_PATH + "/git/commits/" + COMMIT_SHA).equals(path)) {
                return reply(commitReplyJson());
            }
            String matchingPrefix = REPO_PATH + "/git/matching-refs/heads/devflow/draft-pr/";
            if (path.startsWith(matchingPrefix)) {
                if (operationId == null && !refExists) {
                    return reply("[]");
                }
                requireOperation(path.substring(matchingPrefix.length()));
                if (conflictingRef) {
                    return reply("[{\"ref\":\"refs/heads/devflow/draft-pr/" + operationId
                            + "-extra\",\"object\":{\"sha\":\"" + COMMIT_SHA
                            + "\",\"type\":\"commit\"}}]");
                }
                return reply(refExists ? "[" + refJson(operationId) + "]" : "[]");
            }
            String draftRefPrefix = REPO_PATH + "/git/ref/heads/devflow/draft-pr/";
            if (path.startsWith(draftRefPrefix)) {
                String candidate = path.substring(draftRefPrefix.length());
                requireOperation(candidate);
                return reply(refJson(candidate));
            }
            throw new AssertionError("Unexpected read path " + path);
        }

        private void requireOperation(String candidate) {
            assertThat(operationId).isNotNull();
            assertThat(candidate).isEqualTo(operationId);
        }

        private GitHubAppTransport.Reply reply(String payload) throws IOException {
            return new GitHubAppTransport.Reply(json.readTree(payload), false);
        }

        private String repositoryJson() {
            return "{\"id\":456,\"full_name\":\"" + REPO
                    + "\",\"default_branch\":\"" + defaultBranch + "\"}";
        }

        private static String baseRefJson() {
            return "{\"ref\":\"refs/heads/" + BASE_BRANCH + "\",\"object\":{\"sha\":\""
                    + BASE_SHA + "\",\"type\":\"commit\"}}";
        }

        private static String baseCommitJson() {
            return "{\"sha\":\"" + BASE_SHA + "\",\"tree\":{\"sha\":\"" + BASE_TREE + "\"}}";
        }

        private static String treeJson(String treeSha, String blobSha) {
            return "{\"sha\":\"" + treeSha + "\",\"truncated\":false,\"tree\":["
                    + "{\"path\":\"src\",\"mode\":\"040000\",\"type\":\"tree\",\"sha\":\""
                    + PARENT_TREE + "\"},"
                    + "{\"path\":\"src/a.txt\",\"mode\":\"100644\",\"type\":\"blob\",\"sha\":\""
                    + blobSha + "\"}]}";
        }

        private String blobJson() {
            return "{\"sha\":\"" + baseBlob + "\",\"size\":" + baseBytes.length
                    + ",\"encoding\":\"base64\",\"content\":\""
                    + Base64.getEncoder().encodeToString(baseBytes) + "\"}";
        }

        private static String commitReplyJson() {
            return "{\"sha\":\"" + COMMIT_SHA + "\",\"tree\":{\"sha\":\"" + NEW_TREE
                    + "\"},\"parents\":[{\"sha\":\"" + BASE_SHA + "\"}]}";
        }

        private static String refJson(String operation) {
            return "{\"ref\":\"refs/heads/devflow/draft-pr/" + operation
                    + "\",\"object\":{\"sha\":\"" + COMMIT_SHA + "\",\"type\":\"commit\"}}";
        }

        private String pullResponseJson(String operation) {
            return "{\"number\":17,\"state\":\"open\",\"draft\":true,"
                    + "\"html_url\":\"" + PULL_REQUEST_URL + "\","
                    + "\"base\":{\"ref\":\"" + BASE_BRANCH + "\",\"sha\":\"" + pullResponseBaseSha
                    + "\",\"repo\":{\"id\":456,\"full_name\":\"" + REPO + "\"}},"
                    + "\"head\":{\"ref\":\"devflow/draft-pr/" + operation
                    + "\",\"sha\":\"" + COMMIT_SHA
                    + "\",\"repo\":{\"id\":456,\"full_name\":\"" + REPO + "\"}}}";
        }

        private String treeBody() throws IOException {
            ObjectNode root = json.createObjectNode();
            root.put("base_tree", BASE_TREE);
            ArrayNode entries = root.putArray("tree");
            ObjectNode entry = entries.addObject();
            entry.put("path", "src/a.txt");
            entry.put("mode", "100644");
            entry.put("type", "blob");
            entry.put("content", new String(reviewedBytes, StandardCharsets.UTF_8));
            return json.writeValueAsString(root);
        }

        private static String commitBody(String operation) {
            return "{\"message\":\"DevFlow draft " + operation + "\",\"tree\":\"" + NEW_TREE
                    + "\",\"parents\":[\"" + BASE_SHA + "\"],\"author\":{\"name\":\"DevFlow\","
                    + "\"email\":\"devflow@example.invalid\",\"date\":\"" + NOW + "\"},"
                    + "\"committer\":{\"name\":\"DevFlow\",\"email\":\"devflow@example.invalid\","
                    + "\"date\":\"" + NOW + "\"}}";
        }

        private static String refBody(String operation) {
            return "{\"ref\":\"refs/heads/devflow/draft-pr/" + operation
                    + "\",\"sha\":\"" + COMMIT_SHA + "\"}";
        }

        private static String pullBody(String operation) {
            return "{\"title\":\"DevFlow draft " + operation + "\","
                    + "\"body\":\"Draft changes proposed by DevFlow for operation "
                    + operation + ".\",\"head\":\"devflow/draft-pr/" + operation
                    + "\",\"base\":\"" + BASE_BRANCH + "\",\"draft\":true}";
        }

        private record Call(String path, String body) {
        }
    }
}
