package io.devflow.schema;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class ClusteringSchemaTest {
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
            Flyway.configure().dataSource(url, "devflow_migrator", "fixture").load().migrate();
            try (var connection = DriverManager.getConnection(url, "devflow_migrator", "fixture");
                 var statement = connection.createStatement();
                 var result = statement.executeQuery("""
                         SELECT to_regclass('ci_failure_cluster_jobs') IS NOT NULL,
                             EXISTS (SELECT FROM pg_attribute
                                 WHERE attrelid='ci_failures'::regclass AND attname='embedding')
                         """)) {
                assertThat(result.next()).isTrue();
                assertThat(result.getBoolean(1)).isTrue();
                assertThat(result.getBoolean(2)).isFalse();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"pgvector/pgvector:pg17", "postgres:17-alpine"})
    void migrates(String image) throws Exception {
        try (var postgres = new PostgreSQLContainer<>(DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"))) {
            postgres.start();
            var url = postgres.getJdbcUrl();
            var user = postgres.getUsername();
            var password = postgres.getPassword();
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
                    assertThat(rs.getBoolean(1)).isEqualTo(image.startsWith("pgvector"));
                    assertThat(rs.getString(2)).isEqualTo(image.startsWith("pgvector") ? "vector(1536)" : null);
                }
            }
        }
    }
}
