package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.EmbeddingInput;
import io.devflow.ai.api.EmbeddingResult;
import io.devflow.gitci.api.CiFailureClusterRequest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class CiFailureClusterVectorIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));
    private static JdbcTemplate jdbc;
    private static DataSourceTransactionManager transactionManager;

    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final AiServiceApi ai = mock(AiServiceApi.class);
    private CiClusterDatabase database;
    private CiFailureClusterStore store;
    private UUID workspace;
    private UUID repository;
    private UUID correlationId;

    @BeforeAll
    static void migrate() {
        var dataSource = new DriverManagerDataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        transactionManager = new DataSourceTransactionManager(dataSource);
    }

    @BeforeEach
    void setup() {
        jdbc.update("DELETE FROM repositories");
        database = new CiClusterDatabase(jdbc, metrics);
        database.detect();
        assertThat(database.vector()).isTrue();
        store = new CiFailureClusterStore(jdbc, transactionManager, database, 0.85);
        workspace = UUID.randomUUID();
        repository = repository(workspace);
        correlationId = UUID.randomUUID();
    }

    @Test
    void usesExactCosineAtThresholdAndIsolatesModelsAndRepositories() {
        UUID seed = assign(repository, "ValueError", "test/model-a", 1, 0);
        UUID near = assign(repository, "TypeError", "test/model-a", 0.851f, 0.525f);
        UUID below = assign(repository, "ReferenceError", "test/model-a", 0.849f, 0.529f);
        UUID rotated = assign(repository, "SyntaxError", "test/model-b", 1, 0);
        assertThat(cluster(near)).isEqualTo(cluster(seed));
        assertThat(method(near)).isEqualTo("VECTOR");
        assertThat(jdbc.queryForObject("SELECT similarity FROM ci_failures WHERE id=?", Double.class, near))
                .isGreaterThanOrEqualTo(0.85);
        assertThat(cluster(below)).isNotEqualTo(cluster(seed));
        assertThat(cluster(rotated)).isNotEqualTo(cluster(seed));

        UUID sameHash = assign(repository, "ValueError: ignored text", "test/model-b", 1, 0);
        assertThat(cluster(sameHash)).isEqualTo(cluster(seed));
        assertThat(method(sameHash)).isEqualTo("STACK_HASH");
        assertThat(jdbc.queryForObject("SELECT similarity FROM ci_failures WHERE id=?", Double.class, sameHash)).isNull();

        UUID secondRepository = repository(workspace);
        UUID foreign = assign(secondRepository, "ValueError", "test/model-a", 1, 0);
        assertThat(cluster(foreign)).isNotEqualTo(cluster(seed));
    }

    @Test
    void picksLowestClusterIdForTiesAndEarliestSurvivingRepresentative() {
        UUID first = assign(repository, "ValueError", "test/model", 1, 0);
        UUID second = assign(repository, "TypeError", "test/model", 0, 1);
        UUID firstLater = assign(repository, "ValueError: another message", "test/model", 0, 1);
        assertThat(cluster(firstLater)).isEqualTo(cluster(first));
        assertThat(method(firstLater)).isEqualTo("STACK_HASH");

        UUID probe = assign(repository, "SyntaxError", "test/model", 0, 1);
        assertThat(cluster(probe)).isEqualTo(cluster(second));

        jdbc.update("""
                UPDATE ci_failures SET log_expires_at=clock_timestamp()-interval '1 hour',
                    log_ready_at=clock_timestamp()-interval '2 hours'
                WHERE id=?
                """, first);
        store.purge();
        assertThat(jdbc.queryForObject("SELECT embedding IS NULL FROM ci_failures WHERE id=?", Boolean.class, first))
                .isTrue();
        UUID expected = jdbc.queryForObject("""
                SELECT cluster_id FROM ci_failures WHERE id IN (?,?) ORDER BY cluster_id LIMIT 1
                """, UUID.class, first, second);
        UUID tied = assign(repository, "ReferenceError", "test/model", 0, 1);
        assertThat(cluster(tied)).isEqualTo(expected);
        assertThat(method(tied)).isEqualTo("VECTOR");
    }

    @Test
    void fallsBackWhenVectorStatementFailsAndRetainsCommittedHash() {
        UUID first = assign(repository, "ValueError", "test/model", 1, 0);
        jdbc.execute("""
                CREATE FUNCTION reject_cluster_embedding() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'synthetic vector write failure';
                END
                $$;
                CREATE TRIGGER reject_cluster_embedding BEFORE UPDATE OF embedding ON ci_failures
                FOR EACH ROW WHEN (NEW.embedding IS NOT NULL) EXECUTE FUNCTION reject_cluster_embedding();
                """);
        try {
            UUID second = assign(repository, "ValueError: ignored", "test/model", 1, 0);
            assertThat(cluster(second)).isEqualTo(cluster(first));
            assertThat(method(second)).isEqualTo("STACK_HASH");
            assertThat(metrics.counter("devflow.gitci.ci.cluster.fallback", "code", "vector_query_unavailable")
                    .count()).isEqualTo(1);
        } finally {
            jdbc.execute("DROP TRIGGER reject_cluster_embedding ON ci_failures");
            jdbc.execute("DROP FUNCTION reject_cluster_embedding()");
        }
    }

    @Test
    void aTimedOutCallProducesASeparateBoundedFallbackMetric() {
        UUID first = assign(repository, "ValueError", "test/model", 1, 0);
        UUID second = assign(repository, "ValueError: repeated", "timeout", 0, 0);
        assertThat(cluster(second)).isEqualTo(cluster(first));
        assertThat(method(second)).isEqualTo("STACK_HASH");
        assertThat(metrics.counter("devflow.gitci.ci.cluster.fallback", "code", "embedding_timeout")
                .count()).isEqualTo(1);
    }

    private UUID assign(UUID repo, String snippet, String model, float x, float y) {
        UUID failure = UUID.randomUUID();
        UUID pipeline = jdbc.queryForObject("""
                INSERT INTO ci_pipelines(repository_id,pipeline_id,commit_sha,branch,status)
                VALUES (?,?,?,'main','FAILED') RETURNING id
                """, UUID.class, repo, String.valueOf(Math.abs((long) failure.hashCode())), "e".repeat(40));
        jdbc.update("""
                INSERT INTO ci_failures(id,pipeline_id,failure_key,stage_name,job_name,log_status,
                    raw_log_reference,raw_log_snippet,log_bytes,log_digest,log_event_id,log_ready_at,log_expires_at)
                VALUES (?,?,'workflow-run','test','test','READY',?,?,octet_length(CAST(? AS text)),?,?,
                    clock_timestamp(),clock_timestamp()+interval '1 hour')
                """, failure, pipeline, "ci-log:" + failure, snippet, snippet, "b".repeat(64), UUID.randomUUID());
        store.submit(new CiFailureClusterRequest(workspace, repo, failure), correlationId, true);
        doAnswer(invocation -> {
            EmbeddingInput input = invocation.getArgument(0);
            assertThat(input.workspaceId()).isEqualTo(workspace);
            assertThat(input.signature()).matches("error [A-Za-z]+");
            assertThat(MDC.get("correlationId")).isEqualTo(correlationId.toString());
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            if ("timeout".equals(model)) return new EmbeddingResult("TIMEOUT", null, null);
            float[] values = new float[1536];
            values[0] = x;
            values[1] = y;
            return new EmbeddingResult("OK", model, values);
        }).when(ai).embed(any());
        var worker = new CiFailureClusterWorker(store, database, ai, metrics, true, true);
        try {
            worker.runOne();
        } finally {
            worker.close();
        }
        assertThat(cluster(failure)).isNotNull();
        return failure;
    }

    private UUID repository(UUID workspaceId) {
        return jdbc.queryForObject("""
                INSERT INTO repositories(workspace_id,provider,remote_repo_id,name,repository_url,webhook_secret_ref)
                VALUES (?,'GITHUB',?,'test','https://github.com/devflow/test','test:clustering') RETURNING id
                """, UUID.class, workspaceId, UUID.randomUUID().toString());
    }

    private UUID cluster(UUID failure) {
        return jdbc.queryForObject("SELECT cluster_id FROM ci_failures WHERE id=?", UUID.class, failure);
    }

    private String method(UUID failure) {
        return jdbc.queryForObject("SELECT match_method FROM ci_failures WHERE id=?", String.class, failure);
    }
}
