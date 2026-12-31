package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.common.event.WorkspaceMembershipCheckRequestedEvent;
import io.devflow.common.security.AuthenticatedActor;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskGitSummary;
import io.devflow.gitci.api.TaskGitSummaryBatchResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

/**
 * Unit and Spring-proxy tests for T-073 L2: {@link GitCiTaskSummaryQuery} separation,
 * {@link GitCiService#findTaskGitSummaries(UUID, List)}, workspace isolation, dialect-safe
 * {@code SET LOCAL statement_timeout}, and zero HTTP quota/auth coupling.
 */
class GitCiTaskSummaryQueryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T10:00:00Z");
    private static final String SHA_1 = "a1b2c3d4e5f60718293a4b5c6d7e8f9012345678";

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void activityProjectsTheInternalAttemptSeparatelyFromProviderRunAndClusterFailureIds() throws Exception {
        UUID workspaceId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID repositoryId = UUID.randomUUID();
        UUID failureId = UUID.randomUUID();
        UUID pipelineId = UUID.randomUUID();
        StubDatabase db = StubDatabase.forProduct("PostgreSQL");
        db.addCiRow(workspaceId, taskId, repositoryId, SHA_1, T0, T0, false,
                "devflow/core", "https://github.com/devflow/core",
                "9001", 2, "FAILED", "failure", T0, T0, T0, T0, failureId);
        db.ciRows.get(0).put("linked_failed_pipeline_id", pipelineId);

        var candidates = new GitCiTaskSummaryQuery(db.jdbcTemplate())
                .queryCiCandidates(workspaceId, List.of(taskId)).get(taskId);
        var run = GitCiSummaryAggregator.toActivityCiRuns(candidates, 10).get(0);

        JsonNode fields = new ObjectMapper().findAndRegisterModules().valueToTree(run);
        assertThat(fields.path("pipelineId").asText()).isEqualTo(pipelineId.toString());
        assertThat(fields.path("failureId").asText()).isEqualTo(failureId.toString());
        assertThat(fields.path("runId").asText()).isEqualTo("9001");
        assertThat(fields.path("runAttempt").asInt()).isEqualTo(2);
    }

    @Test
    void sameWorkspaceTaskReturnsTypedCommitPrAndCiFields() throws Exception {
        UUID workspaceId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        UUID failureId = UUID.randomUUID();

        StubDatabase db = StubDatabase.forProduct("PostgreSQL");
        db.addCommitRow(workspaceId, taskId, 3, SHA_1, "T-073 implement summary\nMore body", T0,
                "devflow/core", "https://github.com/devflow/core");
        db.addPrRow(workspaceId, taskId, 2, 1, 42, "T-073 PR title", "OPEN", "feature/t-073",
                T0.plusSeconds(30), "devflow/core", "https://github.com/devflow/core");
        db.addCiRow(workspaceId, taskId, repoId, SHA_1, T0, T0, false,
                "devflow/core", "https://github.com/devflow/core",
                "9001", 2, "FAILED", "failure", T0.plusSeconds(5), T0.plusSeconds(45),
                T0.plusSeconds(46), T0.plusSeconds(4), failureId);

        GitCiTaskSummaryQuery query = new GitCiTaskSummaryQuery(db.jdbcTemplate());
        GitCiApi api = new GitCiService(db.jdbcTemplate(), mock(PlatformTransactionManager.class), query);

        TaskGitSummaryBatchResponse response = api.findTaskGitSummaries(workspaceId, List.of(taskId));

        assertThat(response.workspaceId()).isEqualTo(workspaceId);
        assertThat(response.items()).hasSize(1);
        TaskGitSummary summary = response.items().get(0);
        assertThat(summary.taskId()).isEqualTo(taskId);
        assertThat(summary.commitCount()).isEqualTo(3);
        assertThat(summary.latestCommit()).isNotNull();
        assertThat(summary.latestCommit().sha()).isEqualTo(SHA_1);
        assertThat(summary.latestCommit().shortSha()).isEqualTo("a1b2c3d");
        assertThat(summary.latestCommit().messagePreview()).isEqualTo("T-073 implement summary");
        assertThat(summary.latestCommit().url()).isEqualTo("https://github.com/devflow/core/commit/" + SHA_1);
        assertThat(summary.latestCommit().committedAt()).isEqualTo(T0);
        assertThat(summary.latestCommit().repositoryName()).isEqualTo("devflow/core");

        assertThat(summary.prCount()).isEqualTo(2);
        assertThat(summary.openPrCount()).isEqualTo(1);
        assertThat(summary.primaryPr()).isNotNull();
        assertThat(summary.primaryPr().prNumber()).isEqualTo(42);
        assertThat(summary.primaryPr().title()).isEqualTo("T-073 PR title");
        assertThat(summary.primaryPr().status()).isEqualTo("OPEN");
        assertThat(summary.primaryPr().url()).isEqualTo("https://github.com/devflow/core/pull/42");
        assertThat(summary.primaryPr().sourceBranch()).isEqualTo("feature/t-073");
        assertThat(summary.primaryPr().updatedAt()).isEqualTo(T0.plusSeconds(30));
        assertThat(summary.primaryPr().repositoryName()).isEqualTo("devflow/core");

        assertThat(summary.ci()).isNotNull();
        assertThat(summary.ci().status()).isEqualTo("FAILED");
        assertThat(summary.ci().providerConclusion()).isEqualTo("failure");
        assertThat(summary.ci().failedRunCount()).isEqualTo(1);
        assertThat(summary.ci().runId()).isEqualTo("9001");
        assertThat(summary.ci().runAttempt()).isEqualTo(2);
        assertThat(summary.ci().commitSha()).isEqualTo(SHA_1);
        assertThat(summary.ci().repositoryName()).isEqualTo("devflow/core");
        assertThat(summary.ci().url()).isEqualTo("https://github.com/devflow/core/actions/runs/9001/attempts/2");
        assertThat(summary.ci().finishedAt()).isEqualTo(T0.plusSeconds(45));
        assertThat(summary.ci().staleForLatestCommit()).isFalse();

        // All 3 SQL queries strictly filter by r.workspace_id
        assertThat(db.preparedSqls()).hasSize(3);
        assertThat(db.preparedSqls()).allSatisfy(sql -> assertThat(sql).contains("r.workspace_id = ?"));
    }

    @Test
    void foreignWorkspaceTaskReturnsEmptyItemsWithoutLeakingData() throws Exception {
        UUID workspaceA = UUID.randomUUID();
        UUID workspaceB = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();

        StubDatabase db = StubDatabase.forProduct("PostgreSQL");
        db.addCommitRow(workspaceA, taskId, 1, SHA_1, "secret commit", T0,
                "ws-a/repo", "https://github.com/ws-a/repo");
        db.addPrRow(workspaceA, taskId, 1, 1, 7, "secret PR", "OPEN", "feat/a",
                T0, "ws-a/repo", "https://github.com/ws-a/repo");
        db.addCiRow(workspaceA, taskId, repoId, SHA_1, T0, T0, false,
                "ws-a/repo", "https://github.com/ws-a/repo",
                "100", 1, "SUCCESS", "success", T0, T0.plusSeconds(10),
                T0.plusSeconds(10), T0, null);

        GitCiTaskSummaryQuery query = new GitCiTaskSummaryQuery(db.jdbcTemplate());
        GitCiApi api = new GitCiService(db.jdbcTemplate(), mock(PlatformTransactionManager.class), query);

        TaskGitSummaryBatchResponse foreignResponse = api.findTaskGitSummaries(workspaceB, List.of(taskId));

        assertThat(foreignResponse.workspaceId()).isEqualTo(workspaceB);
        assertThat(foreignResponse.items()).isEmpty();
        assertThat(db.boundWorkspaceIds()).containsOnly(workspaceB);
    }

    @Test
    void unlinkedTaskAndEmptyInputsReturnEmptyItems() throws Exception {
        UUID workspaceId = UUID.randomUUID();
        UUID unlinkedTaskId = UUID.randomUUID();

        StubDatabase db = StubDatabase.forProduct("H2");
        GitCiTaskSummaryQuery query = new GitCiTaskSummaryQuery(db.jdbcTemplate());
        GitCiApi api = new GitCiService(db.jdbcTemplate(), mock(PlatformTransactionManager.class), query);

        assertThat(api.findTaskGitSummaries(workspaceId, List.of(unlinkedTaskId)).items()).isEmpty();

        JdbcTemplate untouchedJdbc = mock(JdbcTemplate.class);
        GitCiTaskSummaryQuery emptyQuery = new GitCiTaskSummaryQuery(untouchedJdbc);
        GitCiApi emptyApi = new GitCiService(untouchedJdbc, mock(PlatformTransactionManager.class), emptyQuery);

        assertThat(emptyApi.findTaskGitSummaries(workspaceId, null).items()).isEmpty();
        assertThat(emptyApi.findTaskGitSummaries(workspaceId, List.of()).items()).isEmpty();
        assertThat(emptyApi.findTaskGitSummaries(workspaceId, Collections.singletonList(null)).items()).isEmpty();
        assertThat(emptyApi.findTaskGitSummaries(null, List.of(unlinkedTaskId)).items()).isEmpty();
        verifyNoInteractions(untouchedJdbc);
    }

    @Test
    void batchOver50RejectedAndBatchOf50Allowed() throws Exception {
        UUID workspaceId = UUID.randomUUID();
        JdbcTemplate untouchedJdbc = mock(JdbcTemplate.class);
        GitCiTaskSummaryQuery guardQuery = new GitCiTaskSummaryQuery(untouchedJdbc);
        GitCiApi guardApi = new GitCiService(untouchedJdbc, mock(PlatformTransactionManager.class), guardQuery);

        List<UUID> fiftyOneDistinct = IntStream.range(0, 51).mapToObj(i -> UUID.randomUUID()).toList();
        assertThatThrownBy(() -> guardApi.findTaskGitSummaries(workspaceId, fiftyOneDistinct))
                .isInstanceOf(IllegalArgumentException.class);

        UUID same = UUID.randomUUID();
        List<UUID> fiftyOneDuplicates = Collections.nCopies(51, same);
        assertThatThrownBy(() -> guardApi.findTaskGitSummaries(workspaceId, fiftyOneDuplicates))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(untouchedJdbc);

        // Exactly 50 is accepted
        StubDatabase db = StubDatabase.forProduct("H2");
        List<UUID> fiftyTasks = IntStream.range(0, 50).mapToObj(i -> UUID.randomUUID()).toList();
        db.addCommitRow(workspaceId, fiftyTasks.get(0), 1, SHA_1, "first", T0,
                "devflow/core", "https://github.com/devflow/core");
        GitCiApi api = new GitCiService(db.jdbcTemplate(), mock(PlatformTransactionManager.class),
                new GitCiTaskSummaryQuery(db.jdbcTemplate()));

        TaskGitSummaryBatchResponse fiftyResponse = api.findTaskGitSummaries(workspaceId, fiftyTasks);
        assertThat(fiftyResponse.items()).hasSize(1);
        assertThat(fiftyResponse.items().get(0).taskId()).isEqualTo(fiftyTasks.get(0));

        // Duplicate IDs within 50 are deduplicated so each task appears at most once
        TaskGitSummaryBatchResponse dedupResponse = api.findTaskGitSummaries(
                workspaceId, List.of(fiftyTasks.get(0), fiftyTasks.get(0)));
        assertThat(dedupResponse.items()).hasSize(1);
    }

    @Test
    void findTaskGitSummariesSucceedsWithEmptySecurityContextAndDoesNotConsumeRateLimiter() throws Exception {
        UUID workspaceId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        StubDatabase db = StubDatabase.forProduct("H2");
        db.addCommitRow(workspaceId, taskId, 1, SHA_1, "T-073 commit", T0,
                "devflow/core", "https://github.com/devflow/core");

        GitCiTaskSummaryQuery sharedQuery = new GitCiTaskSummaryQuery(db.jdbcTemplate());
        GitCiReadRateLimiter sharedLimiter = new GitCiReadRateLimiter(2, 60);
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        ApplicationEventPublisher allowAll = event -> {
            if (event instanceof WorkspaceMembershipCheckRequestedEvent check) {
                check.recordDecision(true);
            }
        };

        GitCiReadService readService = new GitCiReadService(
                db.jdbcTemplate(), allowAll, sharedLimiter, metrics, null, sharedQuery);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new GitCiReadController(readService))
                .setControllerAdvice(new GitCiReadControllerAdvice(metrics))
                .build();
        GitCiApi gitCiApi = new GitCiService(db.jdbcTemplate(), mock(PlatformTransactionManager.class), sharedQuery);

        // Empty SecurityContextHolder: calling findTaskGitSummaries > quota limit (5 > 2) succeeds
        SecurityContextHolder.clearContext();
        for (int i = 0; i < 5; i++) {
            TaskGitSummaryBatchResponse res = gitCiApi.findTaskGitSummaries(workspaceId, List.of(taskId));
            assertThat(res.items()).hasSize(1);
        }

        // Even with an authenticated actor in SecurityContextHolder, findTaskGitSummaries never touches HTTP quota
        setActor(actorId);
        for (int i = 0; i < 5; i++) {
            TaskGitSummaryBatchResponse res = gitCiApi.findTaskGitSummaries(workspaceId, List.of(taskId));
            assertThat(res.items()).hasSize(1);
        }

        // Actor still has full HTTP quota of 2 requests
        mvc.perform(get("/api/v1/gitci/workspaces/{ws}/task-summaries", workspaceId)
                        .param("taskIds", taskId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].taskId").value(taskId.toString()))
                .andExpect(jsonPath("$.items[0].commitCount").value(1));

        mvc.perform(get("/api/v1/gitci/workspaces/{ws}/task-summaries", workspaceId)
                        .param("taskIds", taskId.toString()))
                .andExpect(status().isOk());

        // 3rd HTTP request trips the rate limiter
        mvc.perform(get("/api/v1/gitci/workspaces/{ws}/task-summaries", workspaceId)
                        .param("taskIds", taskId.toString()))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));

        // HTTP endpoint still requires authentication when SecurityContextHolder is empty
        SecurityContextHolder.clearContext();
        mvc.perform(get("/api/v1/gitci/workspaces/{ws}/task-summaries", workspaceId)
                        .param("taskIds", taskId.toString()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    void h2DialectSkipsSetLocalStatementTimeout() throws Exception {
        UUID workspaceId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();

        StubDatabase db = StubDatabase.forProduct("H2");
        db.failOnSetLocal();
        db.addCommitRow(workspaceId, taskId, 1, SHA_1, "h2 commit", T0,
                "devflow/core", "https://github.com/devflow/core");

        GitCiTaskSummaryQuery query = new GitCiTaskSummaryQuery(db.jdbcTemplate());
        TaskGitSummaryBatchResponse response = query.queryTaskSummaries(workspaceId, List.of(taskId));

        assertThat(response.items()).hasSize(1);
        assertThat(db.executedStatements()).noneMatch(sql -> sql.contains("SET LOCAL"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PostgreSQL", "postgresql", "PostgreSQL 17.2"})
    void postgresqlDialectExecutesSetLocalStatementTimeout(String productName) throws Exception {
        UUID workspaceId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();

        StubDatabase db = StubDatabase.forProduct(productName);
        db.addCommitRow(workspaceId, taskId, 1, SHA_1, "pg commit", T0,
                "devflow/core", "https://github.com/devflow/core");

        GitCiTaskSummaryQuery query = new GitCiTaskSummaryQuery(db.jdbcTemplate());
        TaskGitSummaryBatchResponse response = query.queryTaskSummaries(workspaceId, List.of(taskId));

        assertThat(response.items()).hasSize(1);
        assertThat(db.executedStatements()).containsExactly("SET LOCAL statement_timeout = '3s'");
        assertThat(db.allOperationsInOrder().get(0)).isEqualTo("EXEC:SET LOCAL statement_timeout = '3s'");
    }

    @Test
    void springProxyRunsQueryTaskSummariesInReadOnlyTxWith3SecondTimeoutAndChecksAuthFirst() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(TxProxyTestConfig.class)) {
            RecordingTxManager txManager = ctx.getBean(RecordingTxManager.class);
            GitCiApi gitCiApi = ctx.getBean(GitCiApi.class);
            GitCiReadService readService = ctx.getBean(GitCiReadService.class);
            AtomicBoolean membershipObservedTxActive = ctx.getBean("membershipObservedTxActive", AtomicBoolean.class);

            UUID workspaceId = UUID.randomUUID();
            UUID taskId = UUID.randomUUID();

            // 1. Internal GitCiApi call runs inside @Transactional(readOnly = true, timeout = 3)
            txManager.reset();
            gitCiApi.findTaskGitSummaries(workspaceId, List.of(taskId));
            assertThat(txManager.startedDefinitions).hasSize(1);
            assertThat(txManager.startedDefinitions.get(0).isReadOnly()).isTrue();
            assertThat(txManager.startedDefinitions.get(0).getTimeout()).isEqualTo(3);

            // 2. HTTP GitCiReadService checks auth/membership BEFORE opening the read-only tx
            txManager.reset();
            setActor(UUID.randomUUID());
            readService.getTaskSummaries(workspaceId, List.of(taskId));
            assertThat(membershipObservedTxActive.get()).isFalse();
            assertThat(txManager.startedDefinitions).hasSize(1);
            assertThat(txManager.startedDefinitions.get(0).isReadOnly()).isTrue();
            assertThat(txManager.startedDefinitions.get(0).getTimeout()).isEqualTo(3);

            // 3. Unauthenticated HTTP call fails before any transaction starts
            txManager.reset();
            SecurityContextHolder.clearContext();
            assertThatThrownBy(() -> readService.getTaskSummaries(workspaceId, List.of(taskId)))
                    .isInstanceOf(GitCiReadException.class)
                    .satisfies(ex -> assertThat(((GitCiReadException) ex).status()).isEqualTo(HttpStatus.UNAUTHORIZED));
            assertThat(txManager.startedDefinitions).isEmpty();
        }
    }

    @Test
    void httpReadServiceTranslatesQueryDataAccessExceptionTo503() {
        setActor(UUID.randomUUID());
        GitCiTaskSummaryQuery failingQuery = mock(GitCiTaskSummaryQuery.class);
        UUID workspaceId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        when(failingQuery.queryTaskSummaries(workspaceId, List.of(taskId)))
                .thenThrow(new DataAccessResourceFailureException("DB timeout"));

        ApplicationEventPublisher allowAll = event -> {
            if (event instanceof WorkspaceMembershipCheckRequestedEvent check) {
                check.recordDecision(true);
            }
        };
        GitCiReadService readService = new GitCiReadService(
                mock(JdbcTemplate.class), allowAll, new GitCiReadRateLimiter(10, 60),
                new SimpleMeterRegistry(), null, failingQuery);

        assertThatThrownBy(() -> readService.getTaskSummaries(workspaceId, List.of(taskId)))
                .isInstanceOf(GitCiReadException.class)
                .satisfies(ex -> {
                    GitCiReadException readEx = (GitCiReadException) ex;
                    assertThat(readEx.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(readEx.code()).isEqualTo("SERVICE_UNAVAILABLE");
                });
        verify(failingQuery, never()).applyStatementTimeoutIfPostgres();
    }

    private static void setActor(UUID userId) {
        AuthenticatedActor principal = () -> userId;
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    @Configuration
    @EnableTransactionManagement
    static class TxProxyTestConfig {

        @Bean
        RecordingTxManager transactionManager() {
            return new RecordingTxManager();
        }

        @Bean
        JdbcTemplate jdbcTemplate() {
            return mock(JdbcTemplate.class);
        }

        @Bean
        GitCiTaskSummaryQuery gitCiTaskSummaryQuery(JdbcTemplate jdbc) {
            return new GitCiTaskSummaryQuery(jdbc);
        }

        @Bean
        GitCiService gitCiService(
                JdbcTemplate jdbc,
                PlatformTransactionManager txManager,
                GitCiTaskSummaryQuery query) {
            return new GitCiService(jdbc, txManager, query);
        }

        @Bean("membershipObservedTxActive")
        AtomicBoolean membershipObservedTxActive() {
            return new AtomicBoolean(true);
        }

        @Bean
        GitCiReadService gitCiReadService(
                JdbcTemplate jdbc,
                RecordingTxManager txManager,
                GitCiTaskSummaryQuery query,
                AtomicBoolean membershipObservedTxActive) {
            ApplicationEventPublisher publisher = event -> {
                if (event instanceof WorkspaceMembershipCheckRequestedEvent check) {
                    membershipObservedTxActive.set(txManager.currentlyActive);
                    check.recordDecision(true);
                }
            };
            return new GitCiReadService(
                    jdbc, publisher, new GitCiReadRateLimiter(100, 60),
                    new SimpleMeterRegistry(), txManager, query);
        }
    }

    static final class RecordingTxManager extends AbstractPlatformTransactionManager {
        final List<TransactionDefinition> startedDefinitions = new ArrayList<>();
        boolean currentlyActive;

        void reset() {
            startedDefinitions.clear();
            currentlyActive = false;
        }

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            startedDefinitions.add(definition);
            currentlyActive = true;
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            currentlyActive = false;
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            currentlyActive = false;
        }
    }

    /**
     * Lightweight fake JDBC database backed by Mockito {@link DataSource}/{@link Connection}
     * that captures executed statements, inspects bound {@code workspaceId}/{@code taskIds},
     * and returns workspace+task-scoped {@link ResultSet} rows without needing H2 or Docker
     * on {@code gitci-impl}'s test classpath.
     */
    private static final class StubDatabase {
        private final String productName;
        private boolean failOnSetLocal;
        private final List<String> executedStatements = new ArrayList<>();
        private final List<String> preparedSqls = new ArrayList<>();
        private final List<String> allOperationsInOrder = new ArrayList<>();
        private final List<UUID> boundWorkspaceIds = new ArrayList<>();
        private final List<Map<String, Object>> commitRows = new ArrayList<>();
        private final List<Map<String, Object>> prRows = new ArrayList<>();
        private final List<Map<String, Object>> ciRows = new ArrayList<>();

        private StubDatabase(String productName) {
            this.productName = productName;
        }

        static StubDatabase forProduct(String productName) {
            return new StubDatabase(productName);
        }

        void failOnSetLocal() {
            this.failOnSetLocal = true;
        }

        void addCommitRow(
                UUID workspaceId, UUID taskId, int commitCount, String sha, String message,
                Instant committedAt, String repoName, String repoUrl) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_workspace_id", workspaceId);
            row.put("task_id", taskId);
            row.put("commit_count", commitCount);
            row.put("sha", sha);
            row.put("message", message);
            row.put("committed_at", Timestamp.from(committedAt));
            row.put("repo_name", repoName);
            row.put("repository_url", repoUrl);
            commitRows.add(row);
        }

        void addPrRow(
                UUID workspaceId, UUID taskId, int prCount, int openPrCount, int prNumber,
                String title, String status, String sourceBranch, Instant effectiveUpdatedAt,
                String repoName, String repoUrl) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_workspace_id", workspaceId);
            row.put("task_id", taskId);
            row.put("pr_count", prCount);
            row.put("open_pr_count", openPrCount);
            row.put("pr_number", prNumber);
            row.put("title", title);
            row.put("status", status);
            row.put("source_branch", sourceBranch);
            row.put("effective_updated_at", Timestamp.from(effectiveUpdatedAt));
            row.put("repo_name", repoName);
            row.put("repository_url", repoUrl);
            prRows.add(row);
        }

        void addCiRow(
                UUID workspaceId, UUID taskId, UUID repositoryId, String sha,
                Instant shaTime, Instant shaCreatedAt, boolean staleForLatestCommit,
                String repoName, String repoUrl, String pipelineId, int runAttempt,
                String status, String conclusion, Instant startedAt, Instant finishedAt,
                Instant providerUpdatedAt, Instant pipelineCreatedAt, UUID failureId) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_workspace_id", workspaceId);
            row.put("task_id", taskId);
            row.put("repository_id", repositoryId);
            row.put("sha", sha);
            row.put("sha_time", Timestamp.from(shaTime));
            row.put("sha_created_at", Timestamp.from(shaCreatedAt));
            row.put("stale_for_latest_commit", staleForLatestCommit);
            row.put("repo_name", repoName);
            row.put("repository_url", repoUrl);
            row.put("pipeline_id", pipelineId);
            row.put("run_attempt", runAttempt);
            row.put("status", status);
            row.put("provider_conclusion", conclusion);
            row.put("started_at", Timestamp.from(startedAt));
            row.put("finished_at", Timestamp.from(finishedAt));
            row.put("provider_updated_at", Timestamp.from(providerUpdatedAt));
            row.put("pipeline_created_at", Timestamp.from(pipelineCreatedAt));
            row.put("failure_id", failureId);
            ciRows.add(row);
        }

        List<String> executedStatements() {
            return executedStatements;
        }

        List<String> preparedSqls() {
            return preparedSqls;
        }

        List<String> allOperationsInOrder() {
            return allOperationsInOrder;
        }

        List<UUID> boundWorkspaceIds() {
            return boundWorkspaceIds;
        }

        JdbcTemplate jdbcTemplate() throws SQLException {
            DataSource ds = mock(DataSource.class);
            when(ds.getConnection()).thenAnswer(inv -> createConnection());
            return new JdbcTemplate(ds);
        }

        private Connection createConnection() throws SQLException {
            Connection conn = mock(Connection.class);
            DatabaseMetaData meta = mock(DatabaseMetaData.class);
            when(meta.getDatabaseProductName()).thenReturn(productName);
            when(conn.getMetaData()).thenReturn(meta);

            when(conn.createStatement()).thenAnswer(inv -> {
                Statement stmt = mock(Statement.class);
                when(stmt.execute(anyString())).thenAnswer(execInv -> {
                    String sql = execInv.getArgument(0);
                    if (failOnSetLocal && sql.toUpperCase().contains("SET LOCAL")) {
                        throw new SQLException("H2 does not support SET LOCAL statement_timeout");
                    }
                    executedStatements.add(sql);
                    allOperationsInOrder.add("EXEC:" + sql);
                    return false;
                });
                return stmt;
            });

            when(conn.prepareStatement(anyString())).thenAnswer(inv -> {
                String sql = inv.getArgument(0);
                preparedSqls.add(sql);
                allOperationsInOrder.add("PREPARE:" + sql);
                return createPreparedStatement(sql);
            });
            return conn;
        }

        private PreparedStatement createPreparedStatement(String sql) throws SQLException {
            Map<Integer, Object> bound = new LinkedHashMap<>();
            PreparedStatement ps = mock(PreparedStatement.class);

            org.mockito.Mockito.doAnswer(inv -> {
                bound.put(inv.getArgument(0), inv.getArgument(1));
                return null;
            }).when(ps).setObject(org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any());

            org.mockito.Mockito.doAnswer(inv -> {
                bound.put(inv.getArgument(0), inv.getArgument(1));
                return null;
            }).when(ps).setObject(
                    org.mockito.ArgumentMatchers.anyInt(),
                    org.mockito.ArgumentMatchers.any(),
                    org.mockito.ArgumentMatchers.anyInt());

            when(ps.executeQuery()).thenAnswer(inv -> {
                // Parameter 1 is always workspaceId in all three queries
                UUID workspaceId = (UUID) bound.get(1);
                if (workspaceId != null) {
                    boundWorkspaceIds.add(workspaceId);
                }
                List<UUID> taskIds = bound.entrySet().stream()
                        .filter(e -> e.getKey() > 1 && e.getValue() instanceof UUID)
                        .map(e -> (UUID) e.getValue())
                        .toList();

                List<Map<String, Object>> source;
                if (sql.contains("matched_pipelines")) {
                    source = ciRows;
                } else if (sql.contains("git_pull_request_task_links")) {
                    source = prRows;
                } else {
                    source = commitRows;
                }

                List<Map<String, Object>> matched = source.stream()
                        .filter(row -> workspaceId != null && workspaceId.equals(row.get("_workspace_id")))
                        .filter(row -> taskIds.contains(row.get("task_id")))
                        .toList();
                return resultSetFor(matched);
            });
            return ps;
        }

        private static ResultSet resultSetFor(List<Map<String, Object>> rows) throws SQLException {
            ResultSet rs = mock(ResultSet.class);
            int[] cursor = {-1};
            when(rs.next()).thenAnswer(inv -> {
                cursor[0]++;
                return cursor[0] < rows.size();
            });
            when(rs.getObject(anyString(), org.mockito.ArgumentMatchers.eq(UUID.class)))
                    .thenAnswer(inv -> rows.get(cursor[0]).get(inv.getArgument(0)));
            when(rs.getString(anyString()))
                    .thenAnswer(inv -> (String) rows.get(cursor[0]).get(inv.getArgument(0)));
            when(rs.getInt(anyString()))
                    .thenAnswer(inv -> ((Number) rows.get(cursor[0]).get(inv.getArgument(0))).intValue());
            when(rs.getBoolean(anyString()))
                    .thenAnswer(inv -> Boolean.TRUE.equals(rows.get(cursor[0]).get(inv.getArgument(0))));
            when(rs.getTimestamp(anyString()))
                    .thenAnswer(inv -> (Timestamp) rows.get(cursor[0]).get(inv.getArgument(0)));
            return rs;
        }
    }
}
