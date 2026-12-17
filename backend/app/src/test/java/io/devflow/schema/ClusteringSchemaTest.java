package io.devflow.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class ClusteringSchemaTest {
    private static final String UNIT_VECTOR_1536 = unitVectorLiteral(1536);

    @Test
    void databaseOwnerWithoutSuperuserRightsCanMigrateInHashMode() throws Exception {
        var image = DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres");
        try (var postgres = new PostgreSQLContainer<>(image)) {
            postgres.start();
            try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                    postgres.getPassword()); var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE devflow_migrator LOGIN PASSWORD 'fixture' NOSUPERUSER");
                statement.execute("CREATE DATABASE devflow_restricted OWNER devflow_migrator");
            }
            String url = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getFirstMappedPort()
                    + "/devflow_restricted";
            var flyway = Flyway.configure().dataSource(url, "devflow_migrator", "fixture").load();
            flyway.migrate();
            flyway.validate();
            try (var connection = DriverManager.getConnection(url, "devflow_migrator", "fixture");
                 var statement = connection.createStatement()) {
                try (var result = statement.executeQuery("""
                        SELECT to_regclass('ci_failure_cluster_jobs') IS NOT NULL,
                            EXISTS (SELECT FROM pg_attribute
                                WHERE attrelid='ci_failures'::regclass AND attname='embedding')
                        """)) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getBoolean(1)).isTrue();
                    assertThat(result.getBoolean(2)).isFalse();
                }
                assertNoVectorClusterSchema(connection, "public");
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"pgvector/pgvector:pg17", "postgres:17-alpine"})
    void migratesBackfillsMemberCountAndEnforcesCentroidConstraints(String image) throws Exception {
        boolean hasVector = image.startsWith("pgvector");
        try (var postgres = new PostgreSQLContainer<>(DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"))) {
            postgres.start();
            var url = postgres.getJdbcUrl();
            var user = postgres.getUsername();
            var password = postgres.getPassword();

            Flyway.configure().dataSource(url, user, password).target("42").load().migrate();
            UUID populatedCluster = UUID.randomUUID();
            UUID emptyCluster = UUID.randomUUID();
            UUID repository = UUID.randomUUID();
            try (var connection = DriverManager.getConnection(url, user, password);
                 var statement = connection.createStatement()) {
                seedRepository(statement, repository);
                statement.execute("INSERT INTO ci_failure_clusters(id, repository_id) VALUES ('"
                        + populatedCluster + "', '" + repository + "'), ('"
                        + emptyCluster + "', '" + repository + "')");
                seedAssignedFailure(statement, repository, populatedCluster, "101");
                seedAssignedFailure(statement, repository, populatedCluster, "102");
            }

            var flyway = Flyway.configure().dataSource(url, user, password).load();
            flyway.migrate();
            flyway.validate();
            try (var connection = DriverManager.getConnection(url, user, password);
                 var statement = connection.createStatement()) {
                statement.execute("SELECT failure_id FROM ci_failure_cluster_jobs LIMIT 0");
                try (var rs = statement.executeQuery("""
                        SELECT EXISTS (SELECT FROM pg_extension WHERE extname='vector'),
                               (SELECT format_type(atttypid,atttypmod) FROM pg_attribute
                                WHERE attrelid='ci_failures'::regclass AND attname='embedding')
                        """)) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getBoolean(1)).isEqualTo(hasVector);
                    assertThat(rs.getString(2)).isEqualTo(hasVector ? "vector(1536)" : null);
                }
                assertThat(queryInt(statement, "SELECT member_count FROM ci_failure_clusters WHERE id='" + populatedCluster + "'"))
                        .isEqualTo(2);
                assertThat(queryInt(statement, "SELECT member_count FROM ci_failure_clusters WHERE id='" + emptyCluster + "'"))
                        .isZero();
                assertThat(queryBoolean(statement, "SELECT updated_at IS NOT NULL FROM ci_failure_clusters WHERE id='" + populatedCluster + "'"))
                        .isTrue();

                if (hasVector) {
                    assertVectorClusterSchema(connection, "public", "public", repository);
                } else {
                    assertNoVectorClusterSchema(connection, "public");
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"pgvector/pgvector:pg17", "postgres:17-alpine"})
    void migratesInCustomSchemaWithoutPublicOnSearchPath(String image) throws Exception {
        boolean hasVector = image.startsWith("pgvector");
        try (var postgres = new PostgreSQLContainer<>(DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"))) {
            postgres.start();
            var url = postgres.getJdbcUrl();
            var user = postgres.getUsername();
            var password = postgres.getPassword();
            String customSchema = "cluster_custom_a";
            try (var connection = DriverManager.getConnection(url, user, password);
                 var statement = connection.createStatement()) {
                statement.execute("CREATE SCHEMA " + customSchema);
            }
            var flyway = Flyway.configure()
                    .dataSource(url, user, password)
                    .schemas(customSchema)
                    .defaultSchema(customSchema)
                    .load();
            flyway.migrate();
            flyway.validate();
            try (var connection = DriverManager.getConnection(url, user, password);
                 var statement = connection.createStatement()) {
                statement.execute("SET search_path TO " + customSchema);
                if (hasVector) {
                    UUID repo = UUID.randomUUID();
                    seedRepository(statement, repo);
                    assertVectorClusterSchema(connection, customSchema, customSchema, repo);
                } else {
                    assertNoVectorClusterSchema(connection, customSchema);
                }
            }
        }
    }

    @Test
    void migratesCentroidInCustomSchemaWhenVectorLivesOutsideSearchPath() throws Exception {
        var image = DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres");
        try (var postgres = new PostgreSQLContainer<>(image)) {
            postgres.start();
            var url = postgres.getJdbcUrl();
            var user = postgres.getUsername();
            var password = postgres.getPassword();
            String extSchema = "ext_vec";
            String appSchema = "cluster_isolated";
            try (var connection = DriverManager.getConnection(url, user, password);
                 var statement = connection.createStatement()) {
                statement.execute("CREATE SCHEMA " + extSchema);
                statement.execute("CREATE SCHEMA " + appSchema);
                statement.execute("CREATE EXTENSION vector SCHEMA " + extSchema);
            }
            Flyway.configure()
                    .dataSource(url, user, password)
                    .schemas(appSchema)
                    .defaultSchema(appSchema)
                    .initSql("SET search_path TO " + appSchema + ", " + extSchema)
                    .target("42")
                    .load()
                    .migrate();
            // Run the remaining migration with neither public nor ext_vec on search_path.
            var flyway = Flyway.configure()
                    .dataSource(url, user, password)
                    .schemas(appSchema)
                    .defaultSchema(appSchema)
                    .load();
            flyway.migrate();
            flyway.validate();
            try (var connection = DriverManager.getConnection(url, user, password);
                 var statement = connection.createStatement()) {
                statement.execute("SET search_path TO " + appSchema);
                UUID repo = UUID.randomUUID();
                seedRepository(statement, repo);
                assertVectorClusterSchema(connection, appSchema, extSchema, repo);
            }
        }
    }

    private static void assertVectorClusterSchema(Connection connection, String tableSchema, String vectorSchema,
                                                  UUID repository) throws SQLException {
        try (var statement = connection.createStatement()) {
            Set<String> columns = tableColumns(statement, tableSchema, "ci_failure_clusters");
            assertThat(columns).contains("member_count", "centroid", "centroid_sum",
                    "centroid_dimensions", "centroid_model_key", "updated_at");
            assertThat(columnType(statement, tableSchema, "ci_failure_clusters", "centroid"))
                    .endsWith("vector(1536)");
            assertThat(columnType(statement, tableSchema, "ci_failure_clusters", "centroid_sum"))
                    .endsWith("vector(1536)");
            assertThat(columnTypeNamespace(statement, tableSchema, "ci_failure_clusters", "centroid"))
                    .isEqualTo(vectorSchema);
            assertThat(columnTypeNamespace(statement, tableSchema, "ci_failure_clusters", "centroid_sum"))
                    .isEqualTo(vectorSchema);

            Set<String> constraints = tableConstraints(statement, tableSchema, "ci_failure_clusters");
            assertThat(constraints).contains("ck_failure_cluster_centroid")
                    .doesNotContain("ck_failure_cluster_centroid_no_vector");

            String indexDef = null;
            try (var rs = statement.executeQuery("SELECT indexdef FROM pg_indexes WHERE schemaname='"
                    + tableSchema + "' AND tablename='ci_failure_clusters' AND indexname='idx_failure_clusters_centroid_hnsw'")) {
                if (rs.next()) indexDef = rs.getString(1);
            }
            assertThat(indexDef).isNotNull()
                    .containsIgnoringCase("USING hnsw")
                    .contains("vector_cosine_ops")
                    .contains("centroid IS NOT NULL");

            String castVec = "CAST('" + UNIT_VECTOR_1536 + "' AS " + vectorSchema + ".vector)";
            // Valid populated centroid succeeds.
            statement.execute("INSERT INTO " + tableSchema
                    + ".ci_failure_clusters(repository_id, member_count, centroid_dimensions, centroid_model_key, centroid, centroid_sum) "
                    + "VALUES ('" + repository + "', 1, 384, 'openai:text-embedding-3-small:v2:384', "
                    + castVec + ", " + castVec + ")");
            // Partial centroid rejected.
            assertCheckViolation(statement, "INSERT INTO " + tableSchema
                    + ".ci_failure_clusters(repository_id, member_count, centroid) VALUES ('"
                    + repository + "', 1, " + castVec + ")");
            // Blank model key rejected.
            assertCheckViolation(statement, "INSERT INTO " + tableSchema
                    + ".ci_failure_clusters(repository_id, member_count, centroid_dimensions, centroid_model_key, centroid, centroid_sum) "
                    + "VALUES ('" + repository + "', 1, 384, '   ', " + castVec + ", " + castVec + ")");
            // Populated centroid with member_count = 0 rejected.
            assertCheckViolation(statement, "INSERT INTO " + tableSchema
                    + ".ci_failure_clusters(repository_id, member_count, centroid_dimensions, centroid_model_key, centroid, centroid_sum) "
                    + "VALUES ('" + repository + "', 0, 384, 'openai:m:v2:384', " + castVec + ", " + castVec + ")");
            // Out-of-range centroid_dimensions rejected.
            assertCheckViolation(statement, "INSERT INTO " + tableSchema
                    + ".ci_failure_clusters(repository_id, member_count, centroid_dimensions, centroid_model_key, centroid, centroid_sum) "
                    + "VALUES ('" + repository + "', 1, 0, 'openai:m:v2:0', " + castVec + ", " + castVec + ")");
            assertCheckViolation(statement, "INSERT INTO " + tableSchema
                    + ".ci_failure_clusters(repository_id, member_count, centroid_dimensions, centroid_model_key, centroid, centroid_sum) "
                    + "VALUES ('" + repository + "', 1, 1537, 'openai:m:v2:1537', " + castVec + ", " + castVec + ")");
        }
    }

    private static void assertNoVectorClusterSchema(Connection connection, String tableSchema) throws SQLException {
        try (var statement = connection.createStatement()) {
            Set<String> columns = tableColumns(statement, tableSchema, "ci_failure_clusters");
            assertThat(columns).contains("member_count", "centroid_dimensions", "centroid_model_key", "updated_at")
                    .doesNotContain("centroid", "centroid_sum");
            Set<String> constraints = tableConstraints(statement, tableSchema, "ci_failure_clusters");
            assertThat(constraints).contains("ck_failure_cluster_centroid_no_vector")
                    .doesNotContain("ck_failure_cluster_centroid");
            assertThat(queryBoolean(statement, "SELECT EXISTS (SELECT 1 FROM pg_indexes WHERE schemaname='"
                    + tableSchema + "' AND indexname='idx_failure_clusters_centroid_hnsw')")).isFalse();

            UUID repo = UUID.randomUUID();
            seedRepository(statement, repo);
            UUID okCluster = UUID.randomUUID();
            statement.execute("INSERT INTO " + tableSchema + ".ci_failure_clusters(id, repository_id) VALUES ('"
                    + okCluster + "', '" + repo + "')");
            assertThat(queryInt(statement, "SELECT member_count FROM " + tableSchema
                    + ".ci_failure_clusters WHERE id='" + okCluster + "'")).isZero();
            assertCheckViolation(statement, "INSERT INTO " + tableSchema
                    + ".ci_failure_clusters(repository_id, centroid_dimensions) VALUES ('" + repo + "', 384)");
            assertCheckViolation(statement, "INSERT INTO " + tableSchema
                    + ".ci_failure_clusters(repository_id, centroid_model_key) VALUES ('" + repo + "', 'openai:m:v2:384')");
        }
    }

    private static void assertCheckViolation(Statement statement, String sql) {
        assertThatThrownBy(() -> statement.execute(sql))
                .isInstanceOf(SQLException.class)
                .extracting(ex -> ((SQLException) ex).getSQLState())
                .isEqualTo("23514");
    }

    private static void seedRepository(Statement statement, UUID repository) throws SQLException {
        statement.execute("INSERT INTO repositories(id, workspace_id, provider, remote_repo_id, name, repository_url, webhook_secret_ref) "
                + "VALUES ('" + repository + "', '" + UUID.randomUUID() + "', 'GITHUB', '" + UUID.randomUUID()
                + "', 'test', 'https://github.com/devflow/test', 'ref:schema')");
    }

    private static void seedAssignedFailure(Statement statement, UUID repository, UUID cluster, String runId) throws SQLException {
        UUID pipeline = UUID.randomUUID();
        UUID failure = UUID.randomUUID();
        statement.execute("INSERT INTO ci_pipelines(id, repository_id, pipeline_id, commit_sha, branch, status) "
                + "VALUES ('" + pipeline + "', '" + repository + "', '" + runId + "', '" + "a".repeat(40) + "', 'main', 'FAILED')");
        statement.execute("INSERT INTO ci_failures(id, pipeline_id, failure_key, stage_name, job_name, log_status, "
                + "raw_log_reference, raw_log_snippet, log_bytes, log_digest, log_event_id, log_ready_at, log_expires_at, "
                + "cluster_id, normalized_hash, normalization_version, match_method, assigned_at) "
                + "VALUES ('" + failure + "', '" + pipeline + "', 'workflow-run', 'test', 'test', 'READY', "
                + "'ci-log:" + failure + "', 'ValueError', 10, '" + "a".repeat(64) + "', '" + UUID.randomUUID() + "', "
                + "CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + interval '1 hour', '" + cluster + "', '"
                + "b".repeat(64) + "', 1, 'SEED', CURRENT_TIMESTAMP)");
    }

    private static Set<String> tableColumns(Statement statement, String schema, String table) throws SQLException {
        Set<String> result = new HashSet<>();
        try (var rs = statement.executeQuery("SELECT a.attname FROM pg_attribute a "
                + "JOIN pg_class c ON c.oid = a.attrelid JOIN pg_namespace n ON n.oid = c.relnamespace "
                + "WHERE n.nspname='" + schema + "' AND c.relname='" + table + "' AND a.attnum > 0 AND NOT a.attisdropped")) {
            while (rs.next()) result.add(rs.getString(1));
        }
        return result;
    }

    private static String columnType(Statement statement, String schema, String table, String column) throws SQLException {
        try (var rs = statement.executeQuery("SELECT format_type(a.atttypid, a.atttypmod) FROM pg_attribute a "
                + "JOIN pg_class c ON c.oid = a.attrelid JOIN pg_namespace n ON n.oid = c.relnamespace "
                + "WHERE n.nspname='" + schema + "' AND c.relname='" + table + "' AND a.attname='" + column + "' AND NOT a.attisdropped")) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static String columnTypeNamespace(Statement statement, String schema, String table, String column) throws SQLException {
        try (var rs = statement.executeQuery("SELECT tn.nspname FROM pg_attribute a "
                + "JOIN pg_class c ON c.oid = a.attrelid JOIN pg_namespace n ON n.oid = c.relnamespace "
                + "JOIN pg_type t ON t.oid = a.atttypid JOIN pg_namespace tn ON tn.oid = t.typnamespace "
                + "WHERE n.nspname='" + schema + "' AND c.relname='" + table + "' AND a.attname='" + column + "' AND NOT a.attisdropped")) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static Set<String> tableConstraints(Statement statement, String schema, String table) throws SQLException {
        Set<String> result = new HashSet<>();
        try (var rs = statement.executeQuery("SELECT con.conname FROM pg_constraint con "
                + "JOIN pg_class c ON c.oid = con.conrelid JOIN pg_namespace n ON n.oid = c.relnamespace "
                + "WHERE n.nspname='" + schema + "' AND c.relname='" + table + "'")) {
            while (rs.next()) result.add(rs.getString(1));
        }
        return result;
    }

    private static int queryInt(Statement statement, String sql) throws SQLException {
        try (var rs = statement.executeQuery(sql)) {
            assertThat(rs.next()).isTrue();
            return rs.getInt(1);
        }
    }

    private static boolean queryBoolean(Statement statement, String sql) throws SQLException {
        try (var rs = statement.executeQuery(sql)) {
            assertThat(rs.next()).isTrue();
            return rs.getBoolean(1);
        }
    }

    private static String unitVectorLiteral(int dimensions) {
        var sb = new StringBuilder(dimensions * 2 + 2).append("[1");
        for (int i = 1; i < dimensions; i++) sb.append(",0");
        return sb.append(']').toString();
    }
}
