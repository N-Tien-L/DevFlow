package io.devflow.split;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import java.nio.file.Files;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.*;

class OwnedHistoryTest {
    private static final String[] OWNERS = {"auth", "board", "gitci", "ai", "notification"};

    @Test
    void gitciWithVector() throws Exception {
        var image = DockerImageName.parse("pgvector/pgvector:pg17@sha256:"
                + "5b07d56d9dff59b4dcfa6bb385f1870c9c4a2f30389bab4444e8d361e0739061")
                .asCompatibleSubstituteFor("postgres");
        try (var pg = new PostgreSQLContainer<>(image).withUsername("postgres").withDatabaseName("postgres")) {
            pg.start();
            var data = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            try (var c = data.getConnection()) {
                execute(c, "CREATE SCHEMA history");
                execute(c, "CREATE EXTENSION pgcrypto");
                execute(c, "CREATE EXTENSION vector");
                Database.configureFlyway(data, "filesystem:../service-gitci/src/main/resources/db/migration").migrate();
                assertEquals(3, count(c, "SELECT count(*) FROM information_schema.columns WHERE "
                        + "table_schema='public' AND udt_name='vector' AND column_name IN "
                        + "('embedding','centroid','centroid_sum')"));
                assertEquals(1, count(c, "SELECT count(*) FROM pg_indexes WHERE "
                        + "indexname='idx_failure_clusters_centroid_hnsw' AND indexdef LIKE '%USING hnsw%'"));
                assertEquals(1, count(c, "SELECT count(*) FROM pg_constraint WHERE conname='ck_failure_cluster_centroid'"));
            }
        }
    }

    @Test
    void isolatedHistoriesAndRuntimePermissions(@TempDir Path next) throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:17-alpine")
                .withUsername("postgres").withDatabaseName("postgres")) {
            pg.start();
            pg.copyFileToContainer(MountableFile.forHostPath("../../scripts/split/provision.sh", 0755), "/provision.sh");
            String password = UUID.randomUUID().toString();
            var setup = pg.execInContainer("sh", "-ec", """
                    mkdir -p /run/secrets
                    echo "$POSTGRES_PASSWORD" > /run/secrets/admin
                    for owner in auth board gitci ai notification; do
                      for kind in migration runtime; do echo "$1" > /run/secrets/${owner}_$kind; done
                    done
                    export PGHOST=localhost PGPASSWORD="$POSTGRES_PASSWORD"
                    psql -U postgres -c "CREATE DATABASE devflow_board"
                    psql -U postgres -c "CREATE ROLE auth_runtime LOGIN PASSWORD '$1'"
                    psql -U postgres -d devflow_board -c "CREATE SCHEMA history"
                    /provision.sh
                    /provision.sh
                    """, "test", password);
            assertEquals(0, setup.getExitCode(), "Provisioning failed");
            String root = "jdbc:postgresql://" + pg.getHost() + ":" + pg.getMappedPort(5432) + "/devflow_";
            try (var admin = DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword())) {
                execute(admin, "CREATE ROLE comparison LOGIN PASSWORD '" + password + "'");
                execute(admin, "GRANT CONNECT ON DATABASE postgres TO comparison");
            }
            try (var reference = DriverManager.getConnection(pg.getJdbcUrl(), "comparison", password)) {
                assertEquals(1, count(reference, "SELECT 1"));
            }
            for (String owner : OWNERS) {
                String url = root + owner;
                assertEquals("42501", assertThrows(SQLException.class, () ->
                        DriverManager.getConnection(url, "comparison", password)).getSQLState());
                for (String suffix : new String[]{"_migration", "_runtime"}) {
                    for (String system : new String[]{"postgres", "template1"}) {
                        String systemUrl = root.substring(0, root.lastIndexOf('/') + 1) + system;
                        var denied = assertThrows(SQLException.class, () ->
                                DriverManager.getConnection(systemUrl, owner + suffix, password));
                        assertEquals("42501", denied.getSQLState());
                    }
                    for (String other : OWNERS) {
                        if (owner.equals(other)) continue;
                        var denied = assertThrows(SQLException.class, () ->
                                DriverManager.getConnection(root + other, owner + suffix, password));
                        assertEquals("42501", denied.getSQLState());
                    }
                }
                String location = "filesystem:" + Path.of("../service-" + owner, "src/main/resources/db/migration").toAbsolutePath();
                var migration = new DriverManagerDataSource(url, owner + "_migration", password);
                Files.writeString(next.resolve("V999999__probe.sql"), "CREATE TABLE schema_probe(id int);");
                var flyway = Database.configureFlyway(migration, location, "filesystem:" + next);
                assertTrue(flyway.migrate().migrationsExecuted > 0);
                assertEquals(0, flyway.migrate().migrationsExecuted);
                flyway.validate();
                try (var c = DriverManager.getConnection(url, owner + "_runtime", password)) {
                    var runtime = new DriverManagerDataSource(url, owner + "_runtime", password);
                    assertTrue(Database.ready(runtime, owner, owner + "_runtime"));
                    assertFalse(Database.ready(runtime, "other", owner + "_runtime"));
                    assertFalse(Database.ready(runtime, owner, owner + "_migration"));
                    assertEquals(0, count(c, "SELECT count(*) FROM public.schema_probe"));
                    assertEquals(0, count(c, "SELECT count(*) FROM pg_tables WHERE schemaname='history' "
                            + "AND tablename <> 'flyway_schema_history'"));
                    checkPrivileges(c, owner);
                    if (owner.equals("notification")) checkNotification(c);
                    if (owner.equals("auth")) checkFamily(c);
                    if (owner.equals("board")) {
                        checkBoard(c);
                        try (var admin = DriverManager.getConnection(url, pg.getUsername(), pg.getPassword())) {
                            execute(admin, "DROP EXTENSION pg_trgm CASCADE");
                            assertFalse(Database.ready(runtime, owner, owner + "_runtime"));
                            execute(admin, "UPDATE history.flyway_schema_history SET checksum=checksum+1 WHERE type='SQL'");
                            assertThrows(org.flywaydb.core.api.exception.FlywayValidateException.class, flyway::validate);
                        }
                    }
                    if (owner.equals("gitci")) assertEquals(0, count(c,
                            "SELECT count(*) FROM information_schema.columns WHERE column_name='embedding'"));
                }
            }
        }
    }

    private static void checkPrivileges(Connection c, String owner) throws SQLException {
        for (String sql : new String[]{"CREATE TABLE public.forbidden(id int)", "CREATE SCHEMA forbidden",
                "CREATE TEMP TABLE forbidden(id int)", "CREATE EXTENSION hstore",
                "DELETE FROM history.flyway_schema_history", "SET ROLE " + owner + "_migration"}) {
            assertEquals("42501", assertThrows(SQLException.class, () -> execute(c, sql)).getSQLState(), sql);
        }
        assertEquals(1, count(c, "SELECT count(*) FROM pg_extension WHERE extname='pgcrypto'"));
        if (owner.equals("board")) assertEquals(1, count(c, "SELECT count(*) FROM pg_extension WHERE extname='pg_trgm'"));
        assertEquals(0, count(c, "SELECT count(*) FROM pg_foreign_table"));
        assertEquals(0, count(c, """
                SELECT count(*) FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind='S'
                  AND (NOT has_sequence_privilege(oid, 'USAGE') OR NOT has_sequence_privilege(oid, 'SELECT')
                  OR has_sequence_privilege(oid, 'UPDATE'))
                """));
        assertEquals(0, count(c, """
                SELECT count(*) FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind='r'
                  AND has_table_privilege(oid, 'TRUNCATE, REFERENCES, TRIGGER')
                """));
        for (String operation : new String[]{"SELECT", "INSERT", "UPDATE", "DELETE"}) {
            assertEquals(0, count(c, "SELECT count(*) FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind='r' AND NOT "
                    + "has_table_privilege(oid, '" + operation + "')"));
        }
    }

    private static void checkBoard(Connection c) throws SQLException {
        c.setAutoCommit(false);
        execute(c, "INSERT INTO boards(name,workspace_id) VALUES ('test',gen_random_uuid())");
        execute(c, "INSERT INTO columns(board_id,name,position,status_category) SELECT id,'todo',0,'TODO' FROM boards");
        execute(c, "INSERT INTO tasks(column_id,title,position) SELECT id,'test',0 FROM columns");
        assertEquals(1, count(c, "SELECT task_number FROM tasks"));
        assertEquals(2, count(c, "SELECT count(*) FROM pg_indexes WHERE tablename='tasks' "
                + "AND indexdef LIKE '%gin_trgm_ops%'"));
        assertEquals(1, count(c, "SELECT 1 WHERE show_trgm('needle') IS NOT NULL"));
        reject(c, "23514", "UPDATE boards SET workspace_id=gen_random_uuid()");
        reject(c, "23514", "UPDATE columns SET board_id=gen_random_uuid()");
        execute(c, "INSERT INTO boards(name, workspace_id) VALUES ('other', gen_random_uuid())");
        execute(c, "INSERT INTO columns(board_id,name,position,status_category) "
                + "SELECT id,'second',0,'TODO' FROM boards WHERE name='other'");
        reject(c, "23514", "UPDATE tasks SET column_id=(SELECT id FROM columns WHERE name='second')");
        execute(c, "INSERT INTO task_assignees(task_id,user_id,position) "
                + "SELECT id,gen_random_uuid(),n FROM tasks CROSS JOIN generate_series(0,1) n");
        assertEquals(2, count(c, "SELECT count(*) FROM task_assignees"));
        reject(c, "23514", "UPDATE tasks SET task_number=2");
        execute(c, "DELETE FROM tasks");
        assertEquals(0, count(c, "SELECT count(*) FROM task_assignees"));
        c.rollback();
        assertEquals(0, count(c, "SELECT count(*) FROM board_task_key_counters"));
    }

    private static void reject(Connection c, String state, String sql) throws SQLException {
        var before = c.setSavepoint();
        assertEquals(state, assertThrows(SQLException.class, () -> execute(c, sql)).getSQLState());
        c.rollback(before);
    }

    private static void checkNotification(Connection c) throws SQLException {
        c.setAutoCommit(false);
        execute(c, "INSERT INTO notification_preferences(user_id) VALUES (gen_random_uuid())");
        assertEquals(1, count(c, "SELECT count(*) FROM notification_preferences WHERE push_enabled "
                + "AND NOT quiet_hours_enabled AND quiet_hours_start='22:00' AND quiet_hours_end='07:00'"));
        execute(c, "INSERT INTO notification_mutes(user_id,workspace_id,scope,target_id) "
                + "VALUES(gen_random_uuid(),gen_random_uuid(),'WORKSPACE',gen_random_uuid())");
        reject(c, "23514", "UPDATE notification_mutes SET scope='UNKNOWN'");
        String insert = "INSERT INTO notification_device_tokens(user_id,token,platform) "
                + "SELECT user_id,'sample','IOS' FROM notification_preferences";
        execute(c, insert);
        reject(c, "23505", insert);
        reject(c, "23514", "UPDATE notification_device_tokens SET platform='UNKNOWN'");
        c.rollback();
    }

    private static void checkFamily(Connection c) throws SQLException {
        c.setAutoCommit(false);
        execute(c, "INSERT INTO users(email,full_name) VALUES ('a@example.test','A'),('b@example.test','B')");
        execute(c, "INSERT INTO oauth_flows(state_hash,binding_hash,intent,code_verifier,expires_at) "
                + "VALUES('state','binding','LOGIN','verifier',now())");
        reject(c, "23514", "UPDATE oauth_flows SET client_type='MOBILE'");
        execute(c, "UPDATE oauth_flows SET client_type='MOBILE', pkce_code_challenge='test', "
                + "mobile_redirect_uri='test://callback', client_state='test'");
        reject(c, "23514", "UPDATE oauth_flows SET client_type='WEB'");
        execute(c, "UPDATE oauth_flows SET intent='LINK', "
                + "user_id=(SELECT id FROM users WHERE full_name='A')");
        execute(c, "UPDATE oauth_flows SET intent='REAUTH'");
        execute(c, """
                INSERT INTO oauth_mobile_completions
                    (user_id,intent,completion_hash,provider_user_id,provider_login,verified_emails,expires_at)
                SELECT id,'REAUTH','completed',1279,'test','[]',now() FROM users WHERE full_name='A'
                """);
        reject(c, "23514", "UPDATE oauth_mobile_completions SET intent='LOGIN'");
        execute(c, "INSERT INTO verification_tokens(user_id,token_hash,type,expires_at) "
                + "SELECT id,'token','OAUTH_MOBILE_HANDOFF',now() FROM users WHERE full_name='A'");
        reject(c, "23514", "UPDATE verification_tokens SET type='OAUTH_MFA_ENROLLMENT'");
        execute(c, "INSERT INTO auth_mfa_verification_attempts(user_id,attempted_at) SELECT id,now() FROM users");
        assertEquals(2, count(c, "SELECT count(*) FROM auth_mfa_verification_attempts"));
        execute(c, """
                INSERT INTO refresh_tokens(id,family_id,user_id,expires_at)
                SELECT gen_random_uuid(),gen_random_uuid(),id,now()+interval '1 hour' FROM users WHERE full_name='A'
                """);
        execute(c, "UPDATE verification_tokens SET type='OAUTH_MFA_ENROLLMENT',family_id=(SELECT id FROM auth_session_families), "
                + "session_token_version=0");
        assertEquals(1, count(c, "SELECT count(*) FROM refresh_tokens WHERE session_token_version=0"));
        reject(c, "23514", "UPDATE oauth_flows SET intent='MFA_ENROLLMENT',"
                + "family_id=(SELECT id FROM auth_session_families), session_token_version=0");
        assertEquals("23503", assertThrows(SQLException.class, () -> execute(c, """
                INSERT INTO refresh_tokens(id,family_id,user_id,expires_at)
                SELECT gen_random_uuid(),f.id,u.id,now()+interval '1 hour'
                FROM auth_session_families f CROSS JOIN users u WHERE u.full_name='B'
                """)).getSQLState());
        c.rollback();
        assertEquals(0, count(c, "SELECT count(*) FROM auth_session_families"));
    }

    private static void execute(Connection c, String sql) throws SQLException {
        try (var statement = c.createStatement()) {
            statement.execute(sql);
        }
    }

    private static int count(Connection c, String sql) throws SQLException {
        try (var statement = c.createStatement(); var rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }
}
