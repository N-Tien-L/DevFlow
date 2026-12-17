package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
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
    void usesExactCosineAtThresholdAndIsolatesModelsDimensionsAndRepositories() {
        UUID seed = assign(repository, "ValueError", "test/model-a", 1536, 1, 0);
        UUID near = assign(repository, "TypeError", "test/model-a", 1536, 0.851f, 0.525f);
        UUID below = assign(repository, "ReferenceError", "test/model-a", 1536, 0.849f, -0.529f);
        UUID rotated = assign(repository, "SyntaxError", "test/model-b", 1536, 1, 0);
        assertThat(cluster(near)).isEqualTo(cluster(seed));
        assertThat(method(near)).isEqualTo("VECTOR");
        assertThat(jdbc.queryForObject("SELECT similarity FROM ci_failures WHERE id=?", Double.class, near))
                .isGreaterThanOrEqualTo(0.85);
        assertThat(cluster(below)).isNotEqualTo(cluster(seed));
        assertThat(cluster(rotated)).isNotEqualTo(cluster(seed));

        UUID sameHash = assign(repository, "ValueError", "test/model-b", 1536, 1, 0);
        assertThat(cluster(sameHash)).isEqualTo(cluster(seed));
        assertThat(method(sameHash)).isEqualTo("STACK_HASH");
        assertThat(jdbc.queryForObject("SELECT similarity FROM ci_failures WHERE id=?", Double.class, sameHash)).isNull();
        // Existing centroid_model_key stays untouched when a different model joins via STACK_HASH.
        assertThat(jdbc.queryForObject("SELECT centroid_model_key FROM ci_failure_clusters WHERE id=?",
                String.class, cluster(seed))).isEqualTo("test/model-a");
        assertThat(memberCount(cluster(seed))).isEqualTo(3);

        // Dimension isolation: 384d vs 256d with the same model key never merge, while matching 384d does.
        UUID dim384 = assign(repository, "KeyError", "test/model-dim", 384, 3, 4);
        UUID dim256 = assign(repository, "IndexError", "test/model-dim", 256, 3, 4);
        UUID dim384Match = assign(repository, "LookupError", "test/model-dim", 384, 6, 8);
        assertThat(cluster(dim256)).isNotEqualTo(cluster(dim384));
        assertThat(cluster(dim384Match)).isEqualTo(cluster(dim384));
        assertThat(method(dim384Match)).isEqualTo("VECTOR");
        assertThat(jdbc.queryForObject("SELECT centroid_dimensions FROM ci_failure_clusters WHERE id=?",
                Integer.class, cluster(dim384))).isEqualTo(384);

        UUID secondRepository = repository(workspace);
        UUID foreign = assign(secondRepository, "ValueError", "test/model-a", 1536, 1, 0);
        assertThat(cluster(foreign)).isNotEqualTo(cluster(seed));

        // Inclusive >= threshold boundary (1.0 == 1.0 matches).
        store = new CiFailureClusterStore(jdbc, transactionManager, database, 1.0);
        UUID exactA = assign(secondRepository, "AssertionError", "test/exact", 384, 1, 0);
        UUID exactB = assign(secondRepository, "RuntimeError", "test/exact", 384, 1, 0);
        assertThat(cluster(exactB)).isEqualTo(cluster(exactA));
        assertThat(method(exactB)).isEqualTo("VECTOR");
    }

    @Test
    void updatesRunningCentroidDeterministicallyBreaksTiesByLowestIdAndHandlesZeroNorm() {
        UUID first = assign(repository, "ValueError", "test/model", 384, 1, 0);
        UUID firstLater = assign(repository, "ValueError", "test/model", 384, 0, 1);
        UUID clusterOne = cluster(first);
        assertThat(cluster(firstLater)).isEqualTo(clusterOne);
        assertThat(method(firstLater)).isEqualTo("STACK_HASH");
        assertThat(memberCount(clusterOne)).isEqualTo(2);

        double[] sum = parseCentroidColumn(clusterOne, "centroid_sum", 2);
        double[] centroid = parseCentroidColumn(clusterOne, "centroid", 2);
        assertThat(sum[0]).isCloseTo(1.0, within(1e-5));
        assertThat(sum[1]).isCloseTo(1.0, within(1e-5));
        assertThat(centroid[0]).isCloseTo(Math.sqrt(0.5), within(1e-5));
        assertThat(centroid[1]).isCloseTo(Math.sqrt(0.5), within(1e-5));

        // A probe near the shifted running centroid (0.7071, 0.7071) joins via VECTOR even though
        // it was strictly below 0.85 against both individual members (1, 0) and (0, 1).
        UUID probe = assign(repository, "SyntaxError", "test/model", 384, 0.7071f, 0.7071f);
        assertThat(cluster(probe)).isEqualTo(clusterOne);
        assertThat(method(probe)).isEqualTo("VECTOR");

        // Tie-breaking: two symmetric clusters at cosine 0.9 with probe (1, 0) -> lowest unsigned UUID (c.id ASC) wins.
        // Pin a high-bit (8...) UUID (inserted first) and a low-bit (0...) UUID; Java's signed UUID.compareTo inverts them.
        UUID tieRepo = repository(workspace);
        UUID lowId = UUID.fromString("00000000-0000-4000-8000-000000000001");
        UUID highId = UUID.fromString("80000000-0000-4000-8000-000000000001");
        assertThat(highId.compareTo(lowId)).isNegative();
        insertClusterWithCentroid(highId, tieRepo, "test/tie", 384, 0.9, 0.4358899);
        insertClusterWithCentroid(lowId, tieRepo, "test/tie", 384, 0.9, -0.4358899);
        UUID tied = assign(tieRepo, "RangeError", "test/tie", 384, 1, 0);
        assertThat(cluster(tied)).isEqualTo(lowId);
        assertThat(method(tied)).isEqualTo("VECTOR");

        // Opposite-vector cancellation leaves existing centroid intact instead of writing zero/NaN.
        UUID cancelRepo = repository(workspace);
        UUID pos = assign(cancelRepo, "ValueError", "test/cancel", 384, 1, 0);
        UUID neg = assign(cancelRepo, "ValueError", "test/cancel", 384, -1, 0);
        assertThat(cluster(neg)).isEqualTo(cluster(pos));
        assertThat(memberCount(cluster(pos))).isEqualTo(2);
        double[] retained = parseCentroidColumn(cluster(pos), "centroid", 2);
        assertThat(retained[0]).isCloseTo(1.0, within(1e-5));
        assertThat(retained[1]).isCloseTo(0.0, within(1e-5));

        // Hash-seeded cluster initializes its centroid when a later member produces an embedding.
        UUID offline = assign(cancelRepo, "KeyError", "unavailable", 384, 0, 0);
        assertThat(jdbc.queryForObject("SELECT centroid IS NULL FROM ci_failure_clusters WHERE id=?",
                Boolean.class, cluster(offline))).isTrue();
        UUID hydrated = assign(cancelRepo, "KeyError", "test/cancel", 384, 0, 1);
        assertThat(cluster(hydrated)).isEqualTo(cluster(offline));
        assertThat(method(hydrated)).isEqualTo("STACK_HASH");
        assertThat(memberCount(cluster(offline))).isEqualTo(2);
        double[] hydratedCentroid = parseCentroidColumn(cluster(offline), "centroid", 2);
        assertThat(hydratedCentroid[1]).isCloseTo(1.0, within(1e-5));
    }

    @Test
    void centroidSurvivesSevenDayLogAndEmbeddingPurge() {
        UUID first = assign(repository, "ValueError", "test/purge", 384, 1, 0);
        UUID clusterId = cluster(first);
        jdbc.update("""
                UPDATE ci_failures
                   SET log_status='EXPIRED',
                       raw_log_snippet=NULL,
                       log_ready_at=clock_timestamp()-interval '8 days',
                       log_expires_at=clock_timestamp()-interval '1 day'
                 WHERE id=?
                """, first);
        store.purge();

        assertThat(jdbc.queryForObject("SELECT embedding IS NULL AND model_key IS NULL FROM ci_failures WHERE id=?",
                Boolean.class, first)).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT centroid IS NOT NULL AND centroid_sum IS NOT NULL
                       AND centroid_dimensions = 384 AND centroid_model_key = 'test/purge'
                       AND member_count = 1
                  FROM ci_failure_clusters WHERE id=?
                """, Boolean.class, clusterId)).isTrue();

        UUID afterPurge = assign(repository, "TypeError", "test/purge", 384, 0.95f, 0.312f);
        assertThat(cluster(afterPurge)).isEqualTo(clusterId);
        assertThat(method(afterPurge)).isEqualTo("VECTOR");
        assertThat(memberCount(clusterId)).isEqualTo(2);
    }

    @Test
    void fallsBackWhenVectorStatementFailsAndRetainsCommittedHash() {
        UUID first = assign(repository, "ValueError", "test/model", 1536, 1, 0);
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
            UUID second = assign(repository, "ValueError", "test/model", 1536, 1, 0);
            assertThat(cluster(second)).isEqualTo(cluster(first));
            assertThat(method(second)).isEqualTo("STACK_HASH");
            assertThat(memberCount(cluster(first))).isEqualTo(2);
            assertThat(metrics.counter("devflow.gitci.ci.cluster.fallback", "code", "vector_query_unavailable")
                    .count()).isEqualTo(1);
        } finally {
            jdbc.execute("DROP TRIGGER reject_cluster_embedding ON ci_failures");
            jdbc.execute("DROP FUNCTION reject_cluster_embedding()");
        }
    }

    @Test
    void aTimedOutCallProducesASeparateBoundedFallbackMetric() {
        UUID first = assign(repository, "ValueError", "test/model", 1536, 1, 0);
        UUID second = assign(repository, "ValueError", "timeout", 1536, 0, 0);
        assertThat(cluster(second)).isEqualTo(cluster(first));
        assertThat(method(second)).isEqualTo("STACK_HASH");
        assertThat(metrics.counter("devflow.gitci.ci.cluster.fallback", "code", "embedding_timeout")
                .count()).isEqualTo(1);
    }

    private UUID assign(UUID repo, String snippet, String model, int dimensions, float x, float y) {
        UUID failure = UUID.randomUUID();
        UUID pipeline = jdbc.queryForObject("""
                INSERT INTO ci_pipelines(repository_id,pipeline_id,commit_sha,branch,status)
                VALUES (?,?,?,'main','FAILED') RETURNING id
                """, UUID.class, repo, failure.toString(), "e".repeat(40));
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
            assertThat(input.signature()).matches("(?s)(?:error|log) .+");
            assertThat(MDC.get("correlationId")).isEqualTo(correlationId.toString());
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            if ("timeout".equals(model)) return new EmbeddingResult("TIMEOUT", null, null);
            if ("unavailable".equals(model)) return EmbeddingResult.unavailable();
            float[] values = new float[dimensions];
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

    private void insertClusterWithCentroid(UUID id, UUID repo, String model, int dimensions, double x, double y) {
        double[] raw = new double[dimensions];
        raw[0] = x;
        raw[1] = y;
        String literal = CiFailureClusterWorker.formatPaddedVector(CiFailureClusterWorker.l2Normalize(raw));
        jdbc.update("""
                INSERT INTO ci_failure_clusters(
                    id, repository_id, member_count, centroid_dimensions, centroid_model_key,
                    centroid, centroid_sum, updated_at
                ) VALUES (?, ?, 1, ?, ?, CAST(? AS vector), CAST(? AS vector), clock_timestamp())
                """, id, repo, dimensions, model, literal, literal);
    }

    private double[] parseCentroidColumn(UUID clusterId, String column, int count) {
        String literal = jdbc.queryForObject(
                "SELECT CAST(" + column + " AS text) FROM ci_failure_clusters WHERE id=?", String.class, clusterId);
        double[] parsed = CiFailureClusterWorker.parseVectorPrefix(literal, count);
        assertThat(parsed).isNotNull();
        return parsed;
    }

    private int memberCount(UUID clusterId) {
        Integer count = jdbc.queryForObject("SELECT member_count FROM ci_failure_clusters WHERE id=?",
                Integer.class, clusterId);
        assertThat(count).isNotNull();
        return count;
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
