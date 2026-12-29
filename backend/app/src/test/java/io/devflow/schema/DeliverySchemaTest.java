package io.devflow.schema;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class DeliverySchemaTest {
    @ParameterizedTest
    @ValueSource(strings = {"postgres:17-alpine"})
    void migrates(String image) throws Exception {
        try (var postgres = new PostgreSQLContainer<>(DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"))) {
            postgres.start();
            var url = postgres.getJdbcUrl();
            var user = postgres.getUsername();
            var password = postgres.getPassword();
            Flyway.configure().dataSource(url, user, password).target("37").load().migrate();
            try (var connection = DriverManager.getConnection(url, user, password);
                 var statement = connection.createStatement()) {
                statement.execute("""
                        WITH seed AS (
                            INSERT INTO users(email,full_name,password_hash)
                            VALUES ('seed@example.invalid','Fixture','fixture') RETURNING id
                        )
                        INSERT INTO notifications(event_id,recipient_id,type,title,content)
                        SELECT gen_random_uuid(), id, 'task.created', 'Assigned', 'Fixture' FROM seed
                        """);
            }
            var flyway = Flyway.configure().dataSource(url, user, password).load();
            flyway.migrate();
            flyway.validate();
            try (var connection = DriverManager.getConnection(url, user, password);
                 var statement = connection.createStatement()) {
                try (var rows = statement.executeQuery("""
                        SELECT (SELECT count(*) FROM notifications JOIN notification_receipts USING(event_id,recipient_id)),
                               (SELECT count(*) FROM notification_email_outbox),
                               (SELECT count(*) FROM pg_indexes WHERE indexname IN
                               ('idx_email_due','idx_email_lease','idx_digest_due','idx_digest_lease','idx_preferences_due'))
                        """)) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getInt(1)).isOne();
                    assertThat(rows.getInt(2)).isZero();
                    assertThat(rows.getInt(3)).isEqualTo(5);
                }
                statement.execute("DELETE FROM users WHERE email='seed@example.invalid'");
                try (var rows = statement.executeQuery("SELECT count(*) FROM notification_receipts")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getInt(1)).isZero();
                }
                try (var rs = statement.executeQuery("""
                        SELECT count(*) FROM pg_indexes WHERE tablename='notification_digest_runs'
                        AND indexdef LIKE '%UNIQUE%recipient_id, local_date%'
                        """)) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getLong(1)).isOne();
                }
            }
        }
    }
}
